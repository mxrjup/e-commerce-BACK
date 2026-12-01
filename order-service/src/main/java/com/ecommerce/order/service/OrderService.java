package com.ecommerce.order.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.Year;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.ecommerce.common.event.OrderPaidEvent;
import com.ecommerce.common.event.OrderStatusChangedEvent;
import com.ecommerce.common.kafka.KafkaTopics;
import com.ecommerce.common.exception.BadRequestException;
import com.ecommerce.common.exception.ConflictException;
import com.ecommerce.common.exception.ResourceNotFoundException;
import com.ecommerce.order.client.CatalogClient;
import com.ecommerce.order.client.CatalogVariantResponse;
import com.ecommerce.order.client.ShippingAddress;
import com.ecommerce.order.client.StoreSettingsClient;
import com.ecommerce.order.client.UserAddressClient;
import com.ecommerce.order.config.StripeProperties;
import com.ecommerce.order.dto.CheckoutItemRequest;
import com.ecommerce.order.dto.CheckoutRequest;
import com.ecommerce.order.dto.CheckoutResponse;
import com.ecommerce.order.dto.OrderDetailResponse;
import com.ecommerce.order.dto.OrderHistoryResponse;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.entity.OrderStatus;
import com.ecommerce.order.entity.SavedPaymentMethod;
import com.ecommerce.order.repository.OrderNumberSequence;
import com.ecommerce.order.repository.OrderRepository;
import com.ecommerce.order.repository.SavedPaymentMethodRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.StripeClient;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.model.Invoice;
import com.stripe.model.PaymentIntent;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ecommerce.order.dto.AdminOrderStatusRequest;
import com.ecommerce.order.entity.DeliveryMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    private final OrderRepository orderRepository;
    private final ShippingService shippingService;
    private final StoreSettingsClient storeSettingsClient;
    private final StripeClient stripeClient;
    private final StripeProperties stripeProperties;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final CatalogClient catalogClient;
    private final UserAddressClient userAddressClient;
    private final StripeCustomerService stripeCustomerService;
    private final StripePaymentMethodService stripePaymentMethodService;
    private final SavedPaymentMethodRepository savedPaymentMethodRepository;
    private final OrderNumberSequence orderNumberSequence;

    @Value("${app.kafka.topics.order-paid:order.paid}")
    private String orderPaidTopic;

    /**
     * Generate an another order number : CMD-YYYY-XXXXXX.
     * Example : CMD-2026-000001
     * Le compteur est une sequence de la base (audit A-02) : deux commandes simultanees n'ont jamais le meme.
     */
    public String generateOrderNumber() {
        return "CMD-" + Year.now().getValue() + "-" + String.format("%06d", orderNumberSequence.next());
    }

    // Lecture en transaction : les lignes (Order.items, chargees a la demande) se lisent avant la fermeture
    // de la session. Sans elle, toute commande ayant des lignes donnait une LazyInitializationException (500).
    @Transactional(readOnly = true)
    public List<OrderResponse> getOrdersForAdmin(Long userId, OrderStatus status, Instant from, Instant to) {
        List<Order> orders;

        if (userId != null && status != null && from != null && to != null) {
            orders = orderRepository.findByUserIdAndStatusAndCreatedAtBetween(userId, status, from, to);
        } else if (userId != null && status != null) {
            orders = orderRepository.findByUserIdAndStatus(userId, status);
        } else if (userId != null && from != null && to != null) {
            orders = orderRepository.findByUserIdAndCreatedAtBetween(userId, from, to);
        } else if (status != null && from != null && to != null) {
            orders = orderRepository.findByStatusAndCreatedAtBetween(status, from, to);
        } else if (userId != null) {
            orders = orderRepository.findByUserId(userId);
        } else if (status != null) {
            orders = orderRepository.findByStatus(status);
        } else if (from != null && to != null) {
            orders = orderRepository.findByCreatedAtBetween(from, to);
        } else {
            orders = orderRepository.findAll();
        }

        return orders.stream()
            .sorted(Comparator.comparing(Order::getCreatedAt).reversed())
            .map(OrderResponse::fromEntity)
            .toList();
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderForAdmin(Long orderId) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Commande introuvable : " + orderId));
        return OrderResponse.fromEntity(order);
    }

    @Transactional(readOnly = true)
    public List<OrderHistoryResponse> getOrderHistory(Long userId) {
        return orderRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
            .map(OrderHistoryResponse::fromEntity)
            .toList();
    }

    @Transactional(readOnly = true)
    public OrderDetailResponse getOrderDetail(Long userId, Long orderId) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Commande introuvable : " + orderId));

        if (!order.getUserId().equals(userId)) {
            throw new ResourceNotFoundException("Commande introuvable : " + orderId);
        }

        return OrderDetailResponse.fromEntity(order);
    }

    // Sans transaction autour (audit A-02) : la commande est enregistree dans sa propre transaction
    // (orderRepository.save), puis Stripe est appele sans rien tenir ouvert en base. Avant, la transaction
    // restait ouverte pendant l'appel a Stripe et bloquait les commandes passees au meme moment.
    public CheckoutResponse checkout(Long userId, String sessionToken, CheckoutRequest request) {
        // Seulement une adresse du carnet de ce client, recopiee telle quelle dans la commande.
        ShippingAddress address = userAddressClient.findAddress(userId, request.getShippingAddressId())
            .orElseThrow(() -> new BadRequestException(
                "Adresse de livraison inconnue pour ce client : " + request.getShippingAddressId()));

        // Audit A-01 : le stock se verifie sur la quantite totale de chaque variante. Ligne par ligne, deux
        // lignes de 2 pour un stock de 2 passaient chacune, et le client payait 4 articles pour 2 en stock.
        Map<Long, Integer> totalPerVariant = new LinkedHashMap<>();
        for (CheckoutItemRequest itemReq : request.getItems()) {
            totalPerVariant.merge(itemReq.getVariantId(), itemReq.getQuantity(), Integer::sum);
        }

        Order order = new Order();
        order.setUserId(userId);
        order.setSessionToken(sessionToken);
        order.setShippingAddressId(request.getShippingAddressId());
        order.setShippingRecipient(address.recipient());
        order.setShippingStreet(address.street());
        order.setShippingComplement(address.complement());
        order.setShippingZipCode(address.zipCode());
        order.setShippingCity(address.city());
        order.setShippingCountry(address.country());
        order.setDeliveryMode(request.getDeliveryMode());
        order.setStatus(order.getStatus());

        BigDecimal totalHt = BigDecimal.ZERO;
        BigDecimal totalTtc = BigDecimal.ZERO;

        for (CheckoutItemRequest itemReq : request.getItems()) {
            CatalogVariantResponse variant = catalogClient.getVariant(itemReq.getVariantId());
            if (variant == null) {
                throw new ConflictException("Variante introuvable dans le catalogue : " + itemReq.getVariantId());
            }
            if (!variant.available()) {
                throw new ConflictException("Variante indisponible dans le catalogue : " + itemReq.getVariantId());
            }
            int requested = totalPerVariant.get(itemReq.getVariantId());
            if (requested > variant.stock()) {
                throw new ConflictException(
                    "Quantité demandée supérieure au stock disponible pour la variante " + itemReq.getVariantId() +
                        " (demande : " + requested + ", stock : " + variant.stock() + ")"
                );
            }

            OrderItem item = new OrderItem(
                order,
                variant.id(),
                variant.designation(),
                variant.unitPriceExclTax(),
                variant.vatRate(),
                variant.purchasePriceExclTax(),
                itemReq.getQuantity()
            );
            order.addItem(item);

            totalHt = totalHt.add(item.getSubTotalExclTax());
            totalTtc = totalTtc.add(item.getSubTotalInclTax());
        }

        // Les reglages du back-office (Parametres) : minimum de commande sur les articles, puis frais de port.
        StoreSettingsClient.ShippingSettings settings = storeSettingsClient.shippingSettings();
        if (totalTtc.compareTo(settings.minimumOrderAmount()) < 0) {
            throw new BadRequestException("Le montant minimum de commande est de "
                + settings.minimumOrderAmount().setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',') + " €");
        }
        BigDecimal shippingFee = shippingService.calculateShippingCost(request.getDeliveryMode(), totalTtc, settings);
        totalTtc = totalTtc.add(shippingFee);

        order.setTotalExclTax(totalHt);
        order.setTotalInclTax(totalTtc);
        // Le numero n'est tire qu'une fois la commande validee : un panier refuse ne consomme pas de numero.
        order.setOrderNumber(generateOrderNumber());
        order = orderRepository.save(order);

        Session session;
        try {
            session = createStripeSession(order, shippingFee, request.getPaymentMethodId());
        } catch (RuntimeException e) {
            // Comme l'ancien rollback : pas de commande en attente sans session de paiement.
            orderRepository.deleteById(order.getId());
            throw e;
        }

        order.setStripeSessionId(session.getId());
        order = orderRepository.save(order);

        return CheckoutResponse.builder()
            .orderId(order.getId())
            .orderNumber(order.getOrderNumber())
            .totalInclTax(order.getTotalInclTax())
            .stripeSessionId(session.getId())
            .stripeCheckoutUrl(session.getUrl())
            .build();
    }

    private Session createStripeSession(Order order, BigDecimal shippingFee, String paymentMethodId) {
        try {
            String stripeCustomerId = stripeCustomerService.getOrCreateStripeCustomer(order.getUserId(), null);

            SessionCreateParams.Builder params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(stripeProperties.getSuccessUrl())
                .setCancelUrl(stripeProperties.getCancelUrl())
                .setCustomer(stripeCustomerId)
                .addPaymentMethodType(SessionCreateParams.PaymentMethodType.CARD)
                // Stripe ne cree une facture pour un paiement Checkout que si on la demande : sans elle,
                // aucune commande n'avait de facture (invoice_url vide, rien a ouvrir dans l'appli).
                .setInvoiceCreation(SessionCreateParams.InvoiceCreation.builder().setEnabled(true).build())
                .setPaymentIntentData(
                    SessionCreateParams.PaymentIntentData.builder()
                        .setSetupFutureUsage(SessionCreateParams.PaymentIntentData.SetupFutureUsage.ON_SESSION)
                        .build()
                )
                .putMetadata("orderNumber", order.getOrderNumber());

            if (paymentMethodId != null && !paymentMethodId.isBlank()) {
                params.putMetadata("paymentMethodId", paymentMethodId);
            }

            if (order.getSessionToken() != null && !order.getSessionToken().isBlank()) {
                params.putMetadata("sessionToken", order.getSessionToken());
            }

            if (order.getUserId() != null) {
                Optional<SavedPaymentMethod> defaultMethod = savedPaymentMethodRepository.findByUserId(order.getUserId()).stream()
                    .filter(SavedPaymentMethod::isDefaultPaymentMethod)
                    .findFirst();
                defaultMethod.ifPresent(method -> params.putMetadata("defaultPaymentMethodId", method.getStripePaymentMethodId()));
            }

            for (OrderItem item : order.getItems()) {
                long subTotalCents = item.getSubTotalInclTax()
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();

                String lineName = item.getQuantity() > 1
                    ? item.getDesignation() + " (x" + item.getQuantity() + ")"
                    : item.getDesignation();

                params.addLineItem(
                    SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(
                            SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency("eur")
                                .setUnitAmount(subTotalCents)
                                .setProductData(
                                    SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                        .setName(lineName)
                                        .build()
                                )
                                .build()
                        )
                        .build()
                );
            }

            if (shippingFee != null && shippingFee.compareTo(BigDecimal.ZERO) > 0) {
                long shippingCents = shippingFee
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();
                params.addLineItem(
                    SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(
                            SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency("eur")
                                .setUnitAmount(shippingCents)
                                .setProductData(
                                    SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                        .setName("Frais de livraison")
                                        .build()
                                )
                                .build()
                        )
                        .build()
                );
            }

            return stripeClient.checkout().sessions().create(params.build());
        } catch (Exception e) {
            throw new RuntimeException("Erreur Stripe : " + e.getMessage(), e);
        }
    }

    @Transactional
    public void handleStripeWebhook(String payload, String sigHeader) {
        Event event;
        try {
            event = Webhook.constructEvent(payload, sigHeader, stripeProperties.getWebhookSecret());
        } catch (SignatureVerificationException e) {
            log.error("Signature invalide pour le webhook Stripe : {}", e.getMessage());
            throw new IllegalArgumentException("Invalild Stripe signature : " + e.getMessage(), e);
        }

        log.info("Evènements Stripe reçu : {}", event.getType());

        if (!("checkout.session.completed".equals(event.getType())
            || "checkout.session.async_payment_succeeded".equals(event.getType()))) {
            return;
        }

        Session session;
        try {
            session = (Session) event.getDataObjectDeserializer().getObject()
                .orElseThrow(() -> new IllegalStateException("Impossible de désérialiser la session Stripe pour cette version d'API"));
        } catch (IllegalStateException e) {
            log.warn("La session Stripe ne peut pas être désérialisée avec la version SDK actuelle ; fallback sur le payload brut : {}", e.getMessage());
            session = getSessionFromRawPayload(payload);
        }

        if (session == null) {
            throw new IllegalStateException("Impossible de récupérer la session Stripe depuis le webhook");
        }

        String paymentStatus = session.getPaymentStatus();
        if (paymentStatus == null || !"paid".equalsIgnoreCase(paymentStatus)) {
            log.info("Événement Stripe ignoré pour la session {} : payment_status={} ", session.getId(), paymentStatus);
            return;
        }

        String sessionId = session.getId();
        log.info("Traitement du paiement validé pour la session Stripe : {}", sessionId);

        Order order = orderRepository.findByStripeSessionId(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("Commande non trouvée pour la session Stripe : " + sessionId));

        if (order.getStatus() != OrderStatus.NEW) {
            log.info("Commande {} non éligible au traitement du webhook (statut actuel : {}). Évènement ignoré.",
                order.getOrderNumber(), order.getStatus());
            return;
        }

        OrderPaidEvent orderPaidEvent = OrderPaidEvent.builder()
            .orderId(order.getId())
            .orderNumber(order.getOrderNumber())
            .userId(order.getUserId())
            .sessionToken(order.getSessionToken())
            .totalInclTax(order.getTotalInclTax())
            // Ce que le catalogue retire du stock (C21) : une entree par ligne de commande.
            .items(order.getItems().stream()
                .map(item -> new OrderPaidEvent.Item(item.getVariantId(), item.getQuantity()))
                .toList())
            .build();

        try {
            kafkaTemplate.send(orderPaidTopic, order.getOrderNumber(), orderPaidEvent)
                .get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.error("Échec de publication Kafka pour la commande {} : {}", order.getOrderNumber(), e.getMessage(), e);
            throw new IllegalStateException("Impossible de publier l'évènement OrderPaid pour la commande " + order.getOrderNumber(), e);
        }

        String invoiceUrl = resolveInvoiceUrl(session);
        if (invoiceUrl != null) {
            order.setInvoiceUrl(invoiceUrl);
        }

        String paymentMethodId = resolvePaymentMethodId(session);
        if (paymentMethodId != null && !paymentMethodId.isBlank()) {
            try {
                stripePaymentMethodService.savePaymentMethod(order.getUserId(), paymentMethodId, true);
                log.info("Méthode de paiement Stripe {} enregistrée pour l'utilisateur {} après paiement de la commande {}",
                    paymentMethodId, order.getUserId(), order.getOrderNumber());
            } catch (Exception e) {
                log.warn("Impossible d'enregistrer la carte Stripe {} pour l'utilisateur {} après paiement de la commande {} : {}",
                    paymentMethodId, order.getUserId(), order.getOrderNumber(), e.getMessage());
            }
        }

        order.setStatus(OrderStatus.IN_PREPARATION);
        orderRepository.save(order);

        log.info("Evènements OrderPaid publié sur Kafka pour la commande {} ", order.getOrderNumber());
    }

    private String resolvePaymentMethodId(Session session) {
        if (session == null) {
            return null;
        }

        if (session.getMetadata() != null && session.getMetadata().containsKey("paymentMethodId")) {
            return session.getMetadata().get("paymentMethodId");
        }

        String paymentIntentId = session.getPaymentIntent();
        if (paymentIntentId == null || paymentIntentId.isBlank()) {
            return null;
        }

        try {
            PaymentIntent paymentIntent = stripeClient.paymentIntents().retrieve(paymentIntentId);
            return paymentIntent != null ? paymentIntent.getPaymentMethod() : null;
        } catch (Exception e) {
            log.warn("Impossible de récupérer le payment_method Stripe pour le PaymentIntent {} via StripeClient : {}",
                paymentIntentId, e.getMessage());
            return null;
        }
    }

    private String resolveInvoiceUrl(Session session) {
        if (session == null) {
            return null;
        }

        String invoiceId = session.getInvoice();
        if (invoiceId == null || invoiceId.isBlank()) {
            if (session.getInvoiceObject() != null && session.getInvoiceObject().getHostedInvoiceUrl() != null) {
                return session.getInvoiceObject().getHostedInvoiceUrl();
            }
            return null;
        }

        try {
            // Par le client configure du service : l'appel statique Invoice.retrieve cherchait une cle
            // globale (Stripe.apiKey) jamais posee, et echouait avec « No API key provided ».
            Invoice invoice = stripeClient.invoices().retrieve(invoiceId);
            return invoice != null ? invoice.getHostedInvoiceUrl() : null;
        } catch (Exception e) {
            log.warn("Impossible de récupérer la facture Stripe {} pour la commande : {}", invoiceId, e.getMessage());
            return null;
        }
    }

    private Session getSessionFromRawPayload(String payload) {
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            JsonNode root = objectMapper.readTree(payload);
            JsonNode dataNode = root.get("data");
            if (dataNode == null || !dataNode.isObject()) {
                return null;
            }

            JsonNode sessionNode = dataNode.get("object");
            if (sessionNode == null || !sessionNode.isObject()) {
                return null;
            }

            Session session = new Session();
            session.setId(sessionNode.has("id") && !sessionNode.get("id").isNull() ? sessionNode.get("id").asText() : null);
            session.setCustomer(sessionNode.has("customer") && !sessionNode.get("customer").isNull()
                ? sessionNode.get("customer").asText()
                : null);
            session.setPaymentIntent(sessionNode.has("payment_intent") && !sessionNode.get("payment_intent").isNull()
                ? sessionNode.get("payment_intent").asText()
                : null);
            session.setPaymentStatus(sessionNode.has("payment_status") && !sessionNode.get("payment_status").isNull()
                ? sessionNode.get("payment_status").asText()
                : null);
            session.setInvoice(sessionNode.has("invoice") && !sessionNode.get("invoice").isNull()
                ? sessionNode.get("invoice").asText()
                : null);

            if (sessionNode.has("metadata") && sessionNode.get("metadata") != null && sessionNode.get("metadata").isObject()) {
                JsonNode metadataNode = sessionNode.get("metadata");
                Map<String, String> metadata = new HashMap<>();
                metadataNode.fields().forEachRemaining(entry -> metadata.put(entry.getKey(), entry.getValue().asText()));
                session.setMetadata(metadata);
            }

            return session;
        } catch (Exception e) {
            log.warn("Fallback Stripe payload JSON invalid : {}", e.getMessage());
            return null;
        }
    }

    /**
     * Le back-office expedie une commande payee, puis la marque livree. Le passage a « en preparation »
     * reste le travail du webhook Stripe, et l'annulation n'est pas proposee : une commande payee
     * demanderait un remboursement Stripe, une commande non payee garde une session Stripe ouverte.
     */
    @Transactional
    public OrderResponse changeStatusForAdmin(Long orderId, AdminOrderStatusRequest request) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Commande introuvable : " + orderId));
        OrderStatus current = order.getStatus();
        OrderStatus next = request.status();

        boolean allowed = (current == OrderStatus.IN_PREPARATION && next == OrderStatus.SHIPPED)
            || (current == OrderStatus.SHIPPED && next == OrderStatus.DELIVERED);
        if (!allowed) {
            throw new ConflictException("La commande " + order.getOrderNumber() + " est « " + current
                + " » : elle ne peut pas passer à « " + next + " ».");
        }

        if (next == OrderStatus.SHIPPED) {
            String carrier = blankToNull(request.carrier());
            String trackingNumber = blankToNull(request.trackingNumber());
            if (order.getDeliveryMode() != DeliveryMode.CLICK_AND_COLLECT
                && (carrier == null || trackingNumber == null)) {
                throw new BadRequestException("Le transporteur et le numéro de suivi sont obligatoires pour expédier.");
            }
            order.setCarrier(carrier);
            order.setTrackingNumber(trackingNumber);
        }

        order.setStatus(next);
        publishStatusChangeAfterCommit(new OrderStatusChangedEvent(
            UUID.randomUUID(),
            Instant.now(),
            order.getId(),
            order.getOrderNumber(),
            order.getUserId(),
            current.name(),
            next.name()
        ));
        return OrderResponse.fromEntity(order);
    }

    /**
     * Apres le commit seulement : une notification ne doit pas annoncer un changement annule.
     * Cle = numero de commande, pour que les evenements d'une meme commande restent dans l'ordre.
     */
    private void publishStatusChangeAfterCommit(OrderStatusChangedEvent event) {
        Runnable send = () -> {
            try {
                kafkaTemplate.send(KafkaTopics.ORDER_STATUS_CHANGED, event.orderNumber(), event);
            } catch (Exception e) {
                log.error("Échec de publication du changement de statut de la commande {} : {}",
                    event.orderNumber(), e.getMessage(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderForInternal(Long orderId, Long userId) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Commande introuvable : " + orderId));
        if (userId != null && !order.getUserId().equals(userId)) {
            throw new ResourceNotFoundException("Commande introuvable : " + orderId);
        }
        return OrderResponse.fromEntity(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderByNumberForInternal(String orderNumber, Long userId) {
        String normalizedOrderNumber = orderNumber == null ? null : orderNumber.trim().toUpperCase(java.util.Locale.ROOT);
        Order order = orderRepository.findByOrderNumber(normalizedOrderNumber)
            .orElseThrow(() -> new ResourceNotFoundException("Commande introuvable : " + orderNumber));
        if (!order.getUserId().equals(userId)) {
            throw new ResourceNotFoundException("Commande introuvable : " + orderNumber);
        }
        return OrderResponse.fromEntity(order);
    }
}
