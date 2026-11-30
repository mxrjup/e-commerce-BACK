package com.ecommerce.cart.service;

import com.ecommerce.cart.client.CatalogClient;
import com.ecommerce.cart.client.CatalogVariantResponse;
import com.ecommerce.cart.dto.AddCartItemRequest;
import com.ecommerce.cart.dto.CartItemResponse;
import com.ecommerce.cart.dto.CartResponse;
import com.ecommerce.cart.dto.SuggestedAccessoryResponse;
import com.ecommerce.cart.entity.Cart;
import com.ecommerce.cart.entity.CartItem;
import com.ecommerce.cart.entity.ProcessedOrderEvent;
import com.ecommerce.cart.repository.CartRepository;
import com.ecommerce.cart.repository.ProcessedOrderEventRepository;
import com.ecommerce.common.exception.BadRequestException;
import com.ecommerce.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class CartService {

    /** Audit A-05 : quantité maximale d'une ligne de panier. */
    public static final int MAX_QUANTITY_PER_LINE = 99;

    private static final int MAX_ACCESSORY_SUGGESTIONS = 8;

    private final CartRepository cartRepository;
    private final ProcessedOrderEventRepository processedOrderEventRepository;
    private final CatalogClient catalogClient;

    /**
     * The cart of the request: the account's when the user is known, the guest
     * one of the session token otherwise.
     *
     * <p>A customer who fills a cart before logging in keeps it: the first
     * request where the account is known and the guest token still points to
     * a guest cart moves its lines into the account's cart, then deletes it.
     * Nothing to call from the app, and nothing lost or counted twice: the
     * guest cart no longer exists afterwards.
     */
    public Cart getOrCreateCart(Long userId, String sessionToken) {

        if (userId != null) {
            Cart userCart = cartRepository.findByUserIdWithItems(userId)
                    .orElseGet(() -> cartRepository.save(new Cart(userId, null)));
            if (sessionToken != null && !sessionToken.trim().isEmpty()) {
                cartRepository.findBySessionTokenWithItems(sessionToken.trim())
                        .filter(guestCart -> guestCart.getUserId() == null)
                        .ifPresent(guestCart -> mergeInto(userCart, guestCart));
            }
            return userCart;
        }

        // Un jeton inconnu n'est jamais repris : seul le serveur en emet (audit A-15, fixation de session).
        if (sessionToken != null && !sessionToken.trim().isEmpty()) {
            Optional<Cart> existing = cartRepository.findBySessionTokenWithItems(sessionToken.trim())
                    .filter(cart -> cart.getUserId() == null);
            if (existing.isPresent()) {
                return existing.get();
            }
        }

        String newSessionToken = UUID.randomUUID().toString();
        return cartRepository.save(new Cart(null, newSessionToken));
    }

    /**
     * The existing cart of the request, without creating one. A guest cart
     * filled before logging in is still merged into the account's (which is
     * then created if needed: the lines must not be lost).
     */
    private Optional<Cart> findCart(Long userId, String sessionToken) {
        String token = sessionToken == null || sessionToken.trim().isEmpty() ? null : sessionToken.trim();
        if (userId != null) {
            Optional<Cart> guestCart = token == null ? Optional.empty()
                    : cartRepository.findBySessionTokenWithItems(token).filter(cart -> cart.getUserId() == null);
            if (guestCart.isPresent()) {
                return Optional.of(getOrCreateCart(userId, token));
            }
            return cartRepository.findByUserIdWithItems(userId);
        }
        return token == null ? Optional.empty() : cartRepository.findBySessionTokenWithItems(token);
    }

    /**
     * Reads the cart. A visitor without cart gets an empty one that is not
     * saved, and no session token: only adding an item creates a cart. Before,
     * every read without token stored an empty cart, and the table grew with
     * each visit.
     */
    public CartResponse getCart(Long userId, String sessionToken) {
        return findCart(userId, sessionToken)
                .map(this::buildEnrichedCartResponse)
                .orElseGet(() -> buildEnrichedCartResponse(new Cart(userId, null)));
    }

    private CartResponse buildEnrichedCartResponse(Cart cart) {
        List<Long> variantIds = cart.getItems().stream()
                .map(CartItem::getVariantId)
                .toList();

        Map<Long, CatalogVariantResponse> variantsById = new HashMap<>();
        catalogClient.getVariants(variantIds)
                .forEach(variant -> variantsById.put(variant.id(), variant));

        List<CartItemResponse> items = cart.getItems().stream()
                .map(item -> enrichCartItem(item, variantsById))
                .toList();

        CartResponse response = CartResponse.fromEntity(cart);
        response.setItems(items);
        response.setTotalItems(items.stream().mapToInt(CartItemResponse::getQuantity).sum());
        response.setSuggestedAccessories(suggestedAccessories(variantIds));
        return response;
    }

    private List<SuggestedAccessoryResponse> suggestedAccessories(List<Long> cartVariantIds) {
        if (cartVariantIds == null || cartVariantIds.isEmpty()) {
            return List.of();
        }

        List<CatalogVariantResponse> candidates = Optional
                .ofNullable(catalogClient.getAccessoryVariants(cartVariantIds, MAX_ACCESSORY_SUGGESTIONS))
                .orElse(List.of());

        return candidates.stream()
                .filter(candidate -> candidate != null && candidate.id() != null)
                .filter(candidate -> !cartVariantIds.contains(candidate.id()))
                .map(SuggestedAccessoryResponse::fromCatalog)
                .toList();
    }

    private CartItemResponse enrichCartItem(CartItem item, Map<Long, CatalogVariantResponse> variantsById) {
        CatalogVariantResponse variant = variantsById.get(item.getVariantId());

        if (variant == null) {
            return CartItemResponse.builder()
                    .id(item.getId())
                    .variantId(item.getVariantId())
                    .quantity(item.getQuantity())
                    .productName(null)
                    .unitPriceExclTax(null)
                    .vatRate(null)
                    .available(false)
                    .imageUrl(null)
                    .status("UNAVAILABLE")
                    .build();
        }

        return CartItemResponse.builder()
                .id(item.getId())
                .variantId(item.getVariantId())
                .quantity(item.getQuantity())
                .productName(variant.designation())
                .unitPriceExclTax(variant.unitPriceExclTax())
                .vatRate(variant.vatRate())
                .available(variant.available())
                .imageUrl(variant.imageUrl())
                .status(variant.available() ? "AVAILABLE" : "UNAVAILABLE")
                .build();
    }

    public CartResponse addItem(Long userId, String sessionToken, AddCartItemRequest request) {
        // Audit A-05 : pas de ligne pour une variante que le catalogue ne connait pas.
        if (catalogClient.getVariant(request.getVariantId()).isEmpty()) {
            throw new ResourceNotFoundException("Variant not found or catalog unavailable: " + request.getVariantId());
        }
        Cart cart = getOrCreateCart(userId, sessionToken);

        Optional<CartItem> existingItem = cart.getItems().stream()
                .filter(item -> item.getVariantId().equals(request.getVariantId()))
                .findFirst();

        if (existingItem.isPresent()) {
            CartItem item = existingItem.get();
            // Audit A-05 : la somme est bornée, elle ne déborde plus en quantité négative.
            long total = (long) item.getQuantity() + request.getQuantity();
            if (total > MAX_QUANTITY_PER_LINE) {
                throw new BadRequestException("A cart line holds at most " + MAX_QUANTITY_PER_LINE + " units");
            }
            item.setQuantity((int) total);
        } else {
            CartItem newItem = new CartItem(cart, request.getVariantId(), request.getQuantity());
            cart.addItem(newItem);
        }

        Cart savedCart = cartRepository.save(cart);
        return buildEnrichedCartResponse(savedCart);
    }


    public CartResponse updateItemQuantity(Long userId, String sessionToken, Long itemId, int newQuantity) {
        // Pas de panier : la ligne n'existe pas non plus, et on n'en cree pas un vide pour le dire.
        Cart cart = findCart(userId, sessionToken)
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found, id: " + itemId));

        CartItem item = cart.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found, id: " + itemId));

        if (newQuantity <= 0) {
            cart.removeItem(item);
        } else {
            item.setQuantity(newQuantity);
        }

        Cart savedCart = cartRepository.save(cart);
        return buildEnrichedCartResponse(savedCart);
    }


    public CartResponse removeItem(Long userId, String sessionToken, Long itemId) {
        // Pas de panier : la ligne n'existe pas non plus, et on n'en cree pas un vide pour le dire.
        Cart cart = findCart(userId, sessionToken)
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found, id: " + itemId));

        CartItem item = cart.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found, id: " + itemId));

        cart.removeItem(item);

        Cart savedCart = cartRepository.save(cart);
        return buildEnrichedCartResponse(savedCart);
    }


    public CartResponse clearCart(Long userId, String sessionToken) {
        Optional<Cart> existing = findCart(userId, sessionToken);
        if (existing.isEmpty()) {
            return buildEnrichedCartResponse(new Cart(userId, null));
        }
        Cart cart = existing.get();

        cart.clearItems();

        Cart savedCart = cartRepository.save(cart);
        return buildEnrichedCartResponse(savedCart);
    }


    public CartResponse mergeCart(Long userId, String sessionToken){
        if (userId == null) {
            throw new IllegalArgumentException("User ID must not be null for cart merge");
        }
        
        if(sessionToken == null || sessionToken.trim().isEmpty()){
            return getCart(userId, null);
        }

        Optional<Cart> guestCartOpt = cartRepository.findBySessionTokenWithItems(sessionToken.trim());

        if(guestCartOpt.isEmpty()){
            return getCart(userId, null);
        }

        Cart userCart = getOrCreateCart(userId, null);
        mergeInto(userCart, guestCartOpt.get());
        return buildEnrichedCartResponse(userCart);
    }

    /** Adds the lines of the guest cart to the user's (summing a variant present in both), then deletes the guest cart. */
    private void mergeInto(Cart userCart, Cart guestCart) {
        for(CartItem guestItem : guestCart.getItems()){

            Optional<CartItem> existingUserItem = userCart.getItems().stream().filter(
                ui -> ui.getVariantId().equals(guestItem.getVariantId())
            ).findFirst();

            if(existingUserItem.isPresent()){

                CartItem userItem = existingUserItem.get();
                userItem.setQuantity((int) Math.min(MAX_QUANTITY_PER_LINE, (long) userItem.getQuantity() + guestItem.getQuantity()));
            }else{
                userCart.addItem(new CartItem(userCart, guestItem.getVariantId(), guestItem.getQuantity()));
            }
        }

        cartRepository.delete(guestCart);
        cartRepository.save(userCart);
    }

}
