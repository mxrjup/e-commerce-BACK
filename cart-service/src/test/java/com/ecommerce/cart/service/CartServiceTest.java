package com.ecommerce.cart.service;

import com.ecommerce.cart.client.CatalogClient;
import com.ecommerce.cart.client.CatalogVariantResponse;
import com.ecommerce.cart.dto.AddCartItemRequest;
import com.ecommerce.cart.dto.CartResponse;
import com.ecommerce.cart.entity.Cart;
import com.ecommerce.cart.repository.CartRepository;
import com.ecommerce.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

@SpringBootTest
@Transactional
class CartServiceTest {

    @Autowired
    private CartService cartService;

    @Autowired
    private CartRepository cartRepository;

    @MockBean
    private CatalogClient catalogClient;

    /** Les jetons d'invite sont emis par le serveur (audit A-15) : on garde celui de chaque panier de test. */
    private final Map<String, String> tokens = new HashMap<>();

    @BeforeEach
    void everyVariantExists() {
        // Audit A-05 : l'ajout verifie que la variante existe dans le catalogue.
        when(catalogClient.getVariant(anyLong())).thenAnswer(call -> Optional.of(new CatalogVariantResponse(
                call.getArgument(0), "Produit", new BigDecimal("10.00"), new BigDecimal("20.00"), true, null)));
    }

    private CartResponse add(String cart, long variantId, int quantity) {
        CartResponse response = cartService.addItem(null, tokens.get(cart), new AddCartItemRequest(variantId, quantity));
        tokens.put(cart, response.getSessionToken());
        return response;
    }

    private String token(String cart) {
        return tokens.get(cart);
    }

    @Test
    @DisplayName("Cart items are enriched with current catalog data on read")
    void testGetCart_EnrichesItemsWithCatalogData() {
        add("my-session-token", 100L, 2);
        when(catalogClient.getVariants(java.util.List.of(100L))).thenReturn(java.util.List.of(new CatalogVariantResponse(
                100L,
                "Produit enrichi",
                new BigDecimal("29.90"),
                new BigDecimal("20.00"),
                true,
                "https://cdn.example.com/produit.png"
        )));

        CartResponse response = cartService.getCart(null, token("my-session-token"));

        assertEquals(1, response.getItems().size());
        assertEquals("Produit enrichi", response.getItems().get(0).getProductName());
        assertEquals(new BigDecimal("29.90"), response.getItems().get(0).getUnitPriceExclTax());
        assertEquals(new BigDecimal("20.00"), response.getItems().get(0).getVatRate());
        assertTrue(response.getItems().get(0).getAvailable());
        assertEquals("https://cdn.example.com/produit.png", response.getItems().get(0).getImageUrl());
    }

    @Test
    @DisplayName("Missing catalog variant is exposed as unavailable instead of stale data")
    void testGetCart_MissingCatalogVariant_IsUnavailable() {
        add("my-session-token", 999L, 1);
        when(catalogClient.getVariant(999L)).thenReturn(Optional.empty());

        CartResponse response = cartService.getCart(null, token("my-session-token"));

        assertEquals(1, response.getItems().size());
        assertFalse(response.getItems().get(0).getAvailable());
        assertEquals("UNAVAILABLE", response.getItems().get(0).getStatus());
    }

    @Test
    @DisplayName("Cart read batches catalog lookups for all cart lines in one call")
    void testGetCart_UsesBatchCatalogLookup() {
        add("my-session-token", 100L, 2);
        add("my-session-token", 200L, 1);

        when(catalogClient.getVariants(java.util.List.of(100L, 200L))).thenReturn(java.util.List.of(
                new CatalogVariantResponse(
                        100L,
                        "Produit enrichi",
                        new BigDecimal("29.90"),
                        new BigDecimal("20.00"),
                        true,
                        "https://cdn.example.com/produit.png"
                ),
                new CatalogVariantResponse(
                        200L,
                        "Autre produit",
                        new BigDecimal("49.90"),
                        new BigDecimal("20.00"),
                        false,
                        "https://cdn.example.com/autre.png"
                )
        ));

        CartResponse response = cartService.getCart(null, token("my-session-token"));

        assertEquals(2, response.getItems().size());
        assertEquals("Produit enrichi", response.getItems().get(0).getProductName());
        assertEquals("UNAVAILABLE", response.getItems().get(1).getStatus());
    }

    @Test
    @DisplayName("Cart read exposes accessory suggestions from catalog associations")
    void testGetCart_ExposesAccessorySuggestions() {
        add("my-session-token", 100L, 1);

        when(catalogClient.getVariants(java.util.List.of(100L))).thenReturn(java.util.List.of(new CatalogVariantResponse(
                100L,
                "Produit principal",
                new BigDecimal("99.90"),
                new BigDecimal("20.00"),
                true,
                "https://cdn.example.com/main.png"
        )));
        when(catalogClient.getAccessoryVariants(java.util.List.of(100L), 8)).thenReturn(java.util.List.of(
                new CatalogVariantResponse(
                        200L,
                        "Accessoire recommandé",
                        new BigDecimal("29.90"),
                        new BigDecimal("20.00"),
                        true,
                        "https://cdn.example.com/accessory.png"
                )
        ));

        CartResponse response = cartService.getCart(null, token("my-session-token"));

        assertEquals(1, response.getSuggestedAccessories().size());
        assertEquals(200L, response.getSuggestedAccessories().get(0).getVariantId());
        assertEquals("Accessoire recommandé", response.getSuggestedAccessories().get(0).getProductName());
    }

    @Test
    @DisplayName("Guest without token: creates and persists a new guest cart in database")
    void testGetOrCreateCart_GuestNew() {
        Cart cart = cartService.getOrCreateCart(null, null);

        assertNotNull(cart);
        assertNotNull(cart.getId());
        assertNotNull(cart.getSessionToken());
        assertNull(cart.getUserId());
        assertTrue(cartRepository.findById(cart.getId()).isPresent());
    }


    @Test
    @DisplayName("Add a new item returns a catalog-enriched response")
    void testAddItem_New() {
        when(catalogClient.getVariants(java.util.List.of(100L))).thenReturn(java.util.List.of(new CatalogVariantResponse(
                100L,
                "Produit enrichi",
                new BigDecimal("29.90"),
                new BigDecimal("20.00"),
                true,
                "https://cdn.example.com/produit.png"
        )));

        AddCartItemRequest request = new AddCartItemRequest(100L, 2);
        CartResponse response = add("my-session-token", request.getVariantId(), request.getQuantity());

        assertEquals(1, response.getItems().size());
        assertEquals(100L, response.getItems().get(0).getVariantId());
        assertEquals(2, response.getItems().get(0).getQuantity());
        assertEquals("Produit enrichi", response.getItems().get(0).getProductName());
        assertEquals(new BigDecimal("29.90"), response.getItems().get(0).getUnitPriceExclTax());
        assertEquals(new BigDecimal("20.00"), response.getItems().get(0).getVatRate());
        assertTrue(response.getItems().get(0).getAvailable());
        assertEquals(2, response.getTotalItems());
    }

    @Test
    @DisplayName("Add existing variant increments quantity in database")
    void testAddItem_IncrementExisting() {
        add("my-session-token", 100L, 2);
        CartResponse response = add("my-session-token", 100L, 3);

        assertEquals(1, response.getItems().size());
        assertEquals(5, response.getItems().get(0).getQuantity());
        assertEquals(5, response.getTotalItems());
    }

    @Test
    @DisplayName("Updating item quantity to 0 removes the row from database")
    void testUpdateItemQuantity_ZeroRemovesItem() {
        CartResponse added = add("my-session-token", 100L, 2);
        Long itemId = added.getItems().get(0).getId();

        CartResponse updated = cartService.updateItemQuantity(null, token("my-session-token"), itemId, 0);

        assertTrue(updated.getItems().isEmpty());
        assertEquals(0, updated.getTotalItems());
    }

    @Test
    @DisplayName("Updating non-existent item throws ResourceNotFoundException")
    void testUpdateItemQuantity_NotFound() {
        assertThrows(ResourceNotFoundException.class, () ->
                cartService.updateItemQuantity(null, "my-session-token", 99999L, 5));
    }

    @Test
    @DisplayName("Removing an item deletes it from cart")
    void testRemoveItem() {
        CartResponse added = add("my-session-token", 100L, 2);
        Long itemId = added.getItems().get(0).getId();

        CartResponse removed = cartService.removeItem(null, token("my-session-token"), itemId);

        assertTrue(removed.getItems().isEmpty());
    }

    @Test
    @DisplayName("Clear cart empties all lines")
    void testClearCart() {
        add("my-session-token", 100L, 2);
        add("my-session-token", 101L, 1);

        CartResponse cleared = cartService.clearCart(null, token("my-session-token"));

        assertTrue(cleared.getItems().isEmpty());
        assertEquals(0, cleared.getTotalItems());
    }

    @Test
    @DisplayName("Merge guest cart into user cart : sums duplicate items quantity and remove guest card")
    void testMergeCart(){

        ///Add items to logged in user cart
        cartService.addItem(1L, null, new AddCartItemRequest(100L, 2));

        ///Add items to guest cart
        add("guest-token-1", 100L, 3);
        add("guest-token-1", 200L, 1);

        CartResponse mergedCart = cartService.mergeCart(1L, token("guest-token-1"));

        //Check if we have 2 differents products in our cart (5 articles with id=1L + 1 article with id=200L -> 2 differents type of articles)
        assertEquals(2, mergedCart.getItems().size());

        //Check the number of product in our cart
        assertEquals(6, mergedCart.getTotalItems());

        //Check if the guest card is correctly removed after the merge
        assertTrue(cartRepository.findBySessionTokenWithItems(token("guest-token-1")).isEmpty());
    }

    @Test
    @DisplayName("A logged-in customer keeps the guest cart filled before logging in, merged once")
    void testGetCart_MergesTheGuestCartOnceTheUserIsKnown() {
        cartService.addItem(7L, null, new AddCartItemRequest(100L, 1));
        add("guest-token-2", 100L, 2);
        add("guest-token-2", 300L, 1);

        // Apres connexion, l'appli envoie encore son jeton d'invite avec chaque requete.
        CartResponse first = cartService.getCart(7L, token("guest-token-2"));
        CartResponse second = cartService.getCart(7L, token("guest-token-2"));

        assertEquals(2, first.getItems().size());
        assertEquals(4, first.getTotalItems());
        assertEquals(4, second.getTotalItems());
        assertTrue(cartRepository.findBySessionTokenWithItems(token("guest-token-2")).isEmpty());
    }

    @Test
    @DisplayName("Adding an item once logged in lands in the account's cart, with the guest lines")
    void testAddItem_LoggedInWithGuestToken_UsesTheAccountCart() {
        add("guest-token-3", 100L, 1);

        CartResponse cart = cartService.addItem(8L, token("guest-token-3"), new AddCartItemRequest(200L, 1));

        assertEquals(2, cart.getTotalItems());
        assertTrue(cartRepository.findByUserIdWithItems(8L).isPresent());
        assertTrue(cartRepository.findBySessionTokenWithItems(token("guest-token-3")).isEmpty());
    }

    @Test
    @DisplayName("Reading, emptying or changing a cart that does not exist stores nothing")
    void testReadsWithoutCart_StoreNothing() {
        long before = cartRepository.count();

        CartResponse anonymous = cartService.getCart(null, null);
        CartResponse staleToken = cartService.getCart(null, "token-of-a-deleted-cart");
        CartResponse newCustomer = cartService.getCart(9L, null);
        cartService.clearCart(null, "token-of-a-deleted-cart");
        assertThrows(ResourceNotFoundException.class,
                () -> cartService.removeItem(null, "token-of-a-deleted-cart", 1L));

        assertEquals(before, cartRepository.count());
        assertEquals(0, anonymous.getTotalItems());
        assertNull(anonymous.getSessionToken());
        assertEquals(0, staleToken.getTotalItems());
        assertEquals(0, newCustomer.getTotalItems());
    }

    @Test
    @DisplayName("The first item added creates the cart and its session token")
    void testAddItem_CreatesTheCartOnlyNow() {
        long before = cartRepository.count();

        CartResponse cart = cartService.addItem(null, null, new AddCartItemRequest(100L, 1));

        assertEquals(before + 1, cartRepository.count());
        assertNotNull(cart.getSessionToken());
        assertEquals(1, cartService.getCart(null, cart.getSessionToken()).getTotalItems());
    }

    @Test
    @DisplayName("A guest cart is still merged when the customer had no cart yet")
    void testGetCart_MergesIntoANewAccountCart() {
        add("guest-token-4", 100L, 2);

        CartResponse cart = cartService.getCart(11L, token("guest-token-4"));

        assertEquals(2, cart.getTotalItems());
        assertTrue(cartRepository.findByUserIdWithItems(11L).isPresent());
        assertTrue(cartRepository.findBySessionTokenWithItems(token("guest-token-4")).isEmpty());
    }

    @Test
    @DisplayName("Merge cart with null userId throws IllegalArgumentException")
    void testMergeCart_NullUserIdThrows() {
            assertThrows(IllegalArgumentException.class, () ->
                    cartService.mergeCart(null, token("guest-token-1")));
    }


    @Test
    @DisplayName("Audit A-15 : a token chosen by the client is never reused, the server issues its own")
    void testAddItem_IgnoresAClientChosenToken() {
        CartResponse cart = cartService.addItem(null, "attacker-chosen-token", new AddCartItemRequest(100L, 1));

        assertNotEquals("attacker-chosen-token", cart.getSessionToken());
        assertTrue(cartRepository.findBySessionTokenWithItems("attacker-chosen-token").isEmpty());
    }

    @Test
    @DisplayName("Audit A-05 : quantities are capped, no overflow, and an unknown variant is refused")
    void testAddItem_CapsQuantitiesAndRefusesUnknownVariants() {
        add("cap", 100L, 98);
        assertThrows(com.ecommerce.common.exception.BadRequestException.class, () -> add("cap", 100L, 2));
        assertEquals(98, cartService.getCart(null, token("cap")).getTotalItems());

        when(catalogClient.getVariant(999999L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> add("cap", 999999L, 1));
    }
}
