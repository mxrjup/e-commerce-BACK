package com.ecommerce.order.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.ecommerce.common.event.OrderPaidEvent;
import com.ecommerce.common.event.OrderStatusChangedEvent;
import com.ecommerce.common.exception.BadRequestException;
import com.ecommerce.common.exception.ConflictException;
import com.ecommerce.common.kafka.KafkaTopics;
import com.ecommerce.order.client.CatalogClient;
import com.ecommerce.order.client.CatalogVariantResponse;
import com.ecommerce.order.client.ShippingAddress;
import com.ecommerce.order.client.StoreSettingsClient;
import com.ecommerce.order.client.UserAddressClient;
import com.ecommerce.order.config.StripeProperties;
import com.ecommerce.order.dto.CheckoutItemRequest;
import com.ecommerce.order.dto.CheckoutRequest;
import com.ecommerce.order.dto.CheckoutResponse;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.entity.DeliveryMode;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.entity.OrderStatus;
import com.ecommerce.order.repository.OrderRepository;
import com.stripe.StripeClient;
import com.stripe.model.Invoice;
import com.stripe.model.PaymentIntent;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Year;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class OrderServiceTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @MockBean(answer = Answers.RETURNS_DEEP_STUBS)
    private StripeClient stripeClient;

    @MockBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    @MockBean
    private CatalogClient catalogClient;

    @MockBean
    private UserAddressClient userAddressClient;

    private static final ShippingAddress HOME =
        new ShippingAddress("Wassim Ben Nacef", "4 place albert 1er", "Bat. B", "34090", "Montpellier", "France");

    @MockBean
    private StoreSettingsClient storeSettingsClient;

    @BeforeEach
    void customerOwnsAddress100() {
        when(userAddressClient.findAddress(1L, 100L)).thenReturn(Optional.of(HOME));
        when(storeSettingsClient.shippingSettings()).thenReturn(new StoreSettingsClient.ShippingSettings(
            new BigDecimal("4.90"), new BigDecimal("9.90"), new BigDecimal("50.00"), BigDecimal.ZERO));
    }

    @Test
    @DisplayName("Checkout below the minimum order amount of the store settings is refused before Stripe")
    void testCheckout_BelowMinimumOrderAmount() throws Exception {
        when(storeSettingsClient.shippingSettings()).thenReturn(new StoreSettingsClient.ShippingSettings(
            new BigDecimal("4.99"), new BigDecimal("9.99"), new BigDecimal("50.00"), new BigDecimal("10.00")));
        when(catalogClient.getVariant(30L)).thenReturn(
            new CatalogVariantResponse(30L, "Patin", new BigDecimal("5.00"), new BigDecimal("20.00"), new BigDecimal("2.00"), 9, true));

        BadRequestException refused = assertThrows(BadRequestException.class, () -> orderService.checkout(1L, null,
            new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(30L, 1)))));

        assertEquals("Le montant minimum de commande est de 10,00 €", refused.getMessage());
        verify(stripeClient.checkout().sessions(), never()).create(any(SessionCreateParams.class));
    }

    @MockBean
    private StripeCustomerService stripeCustomerService;

    @MockBean
    private StripePaymentMethodService stripePaymentMethodService;

    @Autowired
    private StripeProperties stripeProperties;

    @Test
    @DisplayName("Order number format: CMD-YYYY-XXXXXX")
    void testGenerateOrder_Format() {
        String orderNumber = orderService.generateOrderNumber();

        assertTrue(orderNumber.matches("CMD-" + Year.now().getValue() + "-\\d{6}"), orderNumber);
    }

    @Test
    @DisplayName("Incrementing number order (database sequence, audit A-02)")
    void testIncrementingOrderNumber() {
        String first = orderService.generateOrderNumber();
        String second = orderService.generateOrderNumber();

        long firstNumber = Long.parseLong(first.substring(first.lastIndexOf('-') + 1));
        assertEquals(String.format("CMD-%d-%06d", Year.now().getValue(), firstNumber + 1), second);
    }

    @Test
    @DisplayName("Stock is checked on the total quantity of a variant split over several lines (audit A-01)")
    void testCheckout_SameVariantOnTwoLines_ChecksTheTotalAgainstStock() throws Exception {
        when(catalogClient.getVariant(77L)).thenReturn(
            new CatalogVariantResponse(77L, "Souris - Noir", new BigDecimal("40.00"), new BigDecimal("20.00"), new BigDecimal("25.00"), 2, true));
        long ordersBefore = orderRepository.count();

        ConflictException refused = assertThrows(ConflictException.class, () -> orderService.checkout(1L, null,
            new CheckoutRequest(100L, DeliveryMode.STANDARD,
                List.of(new CheckoutItemRequest(77L, 2), new CheckoutItemRequest(77L, 2)))));

        assertTrue(refused.getMessage().contains("demande : 4, stock : 2"), refused.getMessage());
        assertEquals(ordersBefore, orderRepository.count());
        verify(stripeClient.checkout().sessions(), never()).create(any(SessionCreateParams.class));
    }

    @Test
    @DisplayName("A Stripe failure leaves no pending order behind")
    void testCheckout_StripeFailure_RemovesTheOrder() throws Exception {
        when(catalogClient.getVariant(78L)).thenReturn(
            new CatalogVariantResponse(78L, "Clavier", new BigDecimal("50.00"), new BigDecimal("20.00"), new BigDecimal("30.00"), 5, true));
        when(stripeClient.checkout().sessions().create(any(SessionCreateParams.class)))
            .thenThrow(new com.stripe.exception.ApiConnectionException("Stripe is down"));
        long ordersBefore = orderRepository.count();

        assertThrows(RuntimeException.class, () -> orderService.checkout(1L, null,
            new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(78L, 1)))));

        assertEquals(ordersBefore, orderRepository.count());
    }

    @Test
    @DisplayName("Check persistance item of an order")
    void testOrderAndOrderItemPersistence_PriceHistory() {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber(orderService.generateOrderNumber());
        order.setStatus(OrderStatus.NEW);
        order.setDeliveryMode(DeliveryMode.STANDARD);
        OrderItem item = new OrderItem(
            order,
            100L,
            "Écran 27 pouces 144Hz - Noir",
            new BigDecimal("150.00"),
            new BigDecimal("20.00"),
            2
        );
        order.addItem(item);

        Order savedOrder = orderRepository.save(order);

        assertNotNull(savedOrder.getId());
        Optional<Order> fetchedOrder = orderRepository.findByOrderNumber(order.getOrderNumber());
        assertTrue(fetchedOrder.isPresent());

        Order persisted = fetchedOrder.get();
        assertEquals(1, persisted.getItems().size());

        OrderItem persistedItem = persisted.getItems().get(0);
        assertEquals("Écran 27 pouces 144Hz - Noir", persistedItem.getDesignation());
        assertEquals(new BigDecimal("150.00"), persistedItem.getUnitPriceExclTax());
        assertEquals(new BigDecimal("20.00"), persistedItem.getVatRate());
        assertEquals(2, persistedItem.getQuantity());

        assertEquals(new BigDecimal("300.00"), persistedItem.getSubTotalExclTax());
        assertEquals(new BigDecimal("360.00"), persistedItem.getSubTotalInclTax());
    }

    @Test
    @DisplayName("Checkout calculates totals, shipping fee and returns Stripe session")
    void testCheckout_CalculatesTotalsAndCreatesStripeSession() throws Exception {
        when(catalogClient.getVariant(10L)).thenReturn(
            new CatalogVariantResponse(10L, "Souris gamer", new BigDecimal("50.00"), new BigDecimal("20.00"), new BigDecimal("35.00"), 25, true)
        );
        when(catalogClient.getVariant(20L)).thenReturn(
            new CatalogVariantResponse(20L, "Tapis de souris", new BigDecimal("20.00"), new BigDecimal("20.00"), new BigDecimal("12.00"), 15, true)
        );

        Session mockSession = mock(Session.class);
        when(mockSession.getId()).thenReturn("cs_test_123456");
        when(mockSession.getUrl()).thenReturn("https://checkout.stripe.com/pay/cs_test_123456");
        when(stripeClient.checkout().sessions().create(any(SessionCreateParams.class))).thenReturn(mockSession);

        CheckoutItemRequest item1 = new CheckoutItemRequest(10L, 1);
        CheckoutItemRequest item2 = new CheckoutItemRequest(20L, 1);
        CheckoutRequest request = new CheckoutRequest(
            100L,
            DeliveryMode.STANDARD,
            List.of(item1, item2)
        );

        CheckoutResponse response = orderService.checkout(1L, null, request);

        assertNotNull(response);
        assertNotNull(response.getOrderId());
        assertTrue(response.getOrderNumber().startsWith("CMD-"));
        assertEquals(new BigDecimal("84.00"), response.getTotalInclTax());
        assertEquals("cs_test_123456", response.getStripeSessionId());
        assertEquals("https://checkout.stripe.com/pay/cs_test_123456", response.getStripeCheckoutUrl());
    }

    @Test
    @DisplayName("Checkout copies the delivery address into the order")
    void testCheckout_FreezesTheShippingAddress() throws Exception {
        when(catalogClient.getVariant(10L)).thenReturn(
            new CatalogVariantResponse(10L, "Souris gamer", new BigDecimal("50.00"), new BigDecimal("20.00"))
        );
        Session mockSession = mock(Session.class);
        when(mockSession.getId()).thenReturn("cs_test_address");
        when(stripeClient.checkout().sessions().create(any(SessionCreateParams.class))).thenReturn(mockSession);

        CheckoutResponse response = orderService.checkout(1L, null,
            new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(10L, 1))));

        Order order = orderRepository.findById(response.getOrderId()).orElseThrow();
        assertEquals(100L, order.getShippingAddressId());
        assertEquals("Wassim Ben Nacef", order.getShippingRecipient());
        assertEquals("4 place albert 1er", order.getShippingStreet());
        assertEquals("Bat. B", order.getShippingComplement());
        assertEquals("34090", order.getShippingZipCode());
        assertEquals("Montpellier", order.getShippingCity());
        assertEquals("France", order.getShippingCountry());
        assertEquals(HOME, orderService.getOrderDetail(1L, order.getId()).shippingAddress());
    }

    @Test
    @DisplayName("Checkout refuses an address that is not in the customer's address book")
    void testCheckout_RefusesAnotherCustomersAddress() {
        when(userAddressClient.findAddress(1L, 999L)).thenReturn(Optional.empty());
        long ordersBefore = orderRepository.count();

        CheckoutRequest request = new CheckoutRequest(999L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(10L, 1)));

        assertThrows(BadRequestException.class, () -> orderService.checkout(1L, null, request));
        assertEquals(ordersBefore, orderRepository.count());
        verifyNoInteractions(catalogClient);
    }

    @Test
    @DisplayName("Checkout places no order when user-service cannot answer")
    void testCheckout_FailsWhenUserServiceIsDown() {
        when(userAddressClient.findAddress(1L, 100L)).thenThrow(new IllegalStateException("user-service unreachable"));
        long ordersBefore = orderRepository.count();

        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(10L, 1)));

        assertThrows(IllegalStateException.class, () -> orderService.checkout(1L, null, request));
        assertEquals(ordersBefore, orderRepository.count());
    }

    @Test
    @DisplayName("Checkout binds Stripe session to the account Stripe customer")
    void testCheckout_UsesStoredStripeCustomer() throws Exception {
        when(catalogClient.getVariant(10L)).thenReturn(
            new CatalogVariantResponse(10L, "Souris gamer", new BigDecimal("50.00"), new BigDecimal("20.00"))
        );
        when(stripeCustomerService.getOrCreateStripeCustomer(1L, null)).thenReturn("cus_account_123");

        Session mockSession = mock(Session.class);
        when(mockSession.getId()).thenReturn("cs_test_customer_bound");
        when(mockSession.getUrl()).thenReturn("https://checkout.stripe.com/pay/cs_test_customer_bound");

        ArgumentCaptor<SessionCreateParams> paramsCaptor = ArgumentCaptor.forClass(SessionCreateParams.class);
        when(stripeClient.checkout().sessions().create(paramsCaptor.capture())).thenReturn(mockSession);

        CheckoutRequest request = new CheckoutRequest(
            100L,
            DeliveryMode.STANDARD,
            List.of(new CheckoutItemRequest(10L, 1))
        );

        orderService.checkout(1L, null, request);

        SessionCreateParams params = paramsCaptor.getValue();
        assertEquals("cus_account_123", params.getCustomer());
        verify(stripeCustomerService).getOrCreateStripeCustomer(1L, null);
    }

    @Test
    @DisplayName("Checkout stores the selected payment method and enables future usage on the payment intent")
    void testCheckout_UsesSelectedPaymentMethodAndFutureUsage() throws Exception {
        when(catalogClient.getVariant(50L)).thenReturn(
            new CatalogVariantResponse(50L, "Clavier mécanique", new BigDecimal("80.00"), new BigDecimal("20.00"), new BigDecimal("60.00"), 12, true)
        );
        when(stripeCustomerService.getOrCreateStripeCustomer(1L, null)).thenReturn("cus_account_456");

        Session mockSession = mock(Session.class);
        when(mockSession.getId()).thenReturn("cs_test_future_usage");
        when(mockSession.getUrl()).thenReturn("https://checkout.stripe.com/pay/cs_test_future_usage");

        ArgumentCaptor<SessionCreateParams> paramsCaptor = ArgumentCaptor.forClass(SessionCreateParams.class);
        when(stripeClient.checkout().sessions().create(paramsCaptor.capture())).thenReturn(mockSession);

        CheckoutRequest request = new CheckoutRequest(
            100L,
            DeliveryMode.STANDARD,
            List.of(new CheckoutItemRequest(50L, 1)),
            "pm_selected_123"
        );

        orderService.checkout(1L, null, request);

        SessionCreateParams params = paramsCaptor.getValue();
        assertEquals("pm_selected_123", params.getMetadata().get("paymentMethodId"));
        assertEquals(SessionCreateParams.PaymentIntentData.SetupFutureUsage.ON_SESSION,
            params.getPaymentIntentData().getSetupFutureUsage());
    }

    @Test
    @DisplayName("Checkout sends exact line amount to Stripe avoiding any cent rounding drift")
    void testCheckout_ExactStripeAmountRounding() throws Exception {
        Session mockSession = mock(Session.class);
        when(mockSession.getId()).thenReturn("cs_test_exact");
        when(mockSession.getUrl()).thenReturn("https://checkout.stripe.com/pay/cs_test_exact");

        org.mockito.ArgumentCaptor<SessionCreateParams> paramsCaptor =
            org.mockito.ArgumentCaptor.forClass(SessionCreateParams.class);
        when(stripeClient.checkout().sessions().create(paramsCaptor.capture())).thenReturn(mockSession);

        when(catalogClient.getVariant(30L)).thenReturn(
            new CatalogVariantResponse(30L, "Livre technique", new BigDecimal("10.05"), new BigDecimal("5.50"), new BigDecimal("7.50"), 10, true)
        );

        CheckoutItemRequest item = new CheckoutItemRequest(30L, 3);
        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.CLICK_AND_COLLECT, List.of(item));

        CheckoutResponse response = orderService.checkout(1L, null, request);

        assertEquals(new BigDecimal("31.81"), response.getTotalInclTax());

        SessionCreateParams params = paramsCaptor.getValue();
        long totalStripeCents = params.getLineItems().stream()
            .mapToLong(li -> li.getPriceData().getUnitAmount() * li.getQuantity())
            .sum();
        assertEquals(3181L, totalStripeCents);
        assertEquals("Livre technique (x3)", params.getLineItems().get(0).getPriceData().getProductData().getName());
        assertEquals(1L, params.getLineItems().get(0).getQuantity());
    }

    @Test
    @DisplayName("Admin can list filtered orders")
    void testGetOrdersForAdmin_FiltersByUserAndStatus() {
        Order order1 = new Order();
        order1.setUserId(9L);
        order1.setOrderNumber("CMD-2026-000200");
        order1.setStatus(OrderStatus.NEW);
        orderRepository.save(order1);

        Order order2 = new Order();
        order2.setUserId(9L);
        order2.setOrderNumber("CMD-2026-000201");
        order2.setStatus(OrderStatus.IN_PREPARATION);
        orderRepository.save(order2);

        List<OrderResponse> orders = orderService.getOrdersForAdmin(9L, OrderStatus.NEW, null, null);

        assertEquals(1, orders.size());
        assertEquals("CMD-2026-000200", orders.get(0).getOrderNumber());
    }

    @Test
    @DisplayName("Admin can fetch a complete order detail")
    void testGetOrderForAdmin_ReturnsOrderDetail() {
        Order order = new Order();
        order.setUserId(7L);
        order.setOrderNumber("CMD-2026-000310");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingAddressId(123L);
        order.setDeliveryMode(DeliveryMode.STANDARD);
        order.setTotalExclTax(new BigDecimal("99.00"));
        order.setTotalInclTax(new BigDecimal("118.80"));

        OrderItem item = new OrderItem(order, 55L, "Casque audio", new BigDecimal("99.00"), new BigDecimal("20.00"), 1);
        order.addItem(item);

        Order saved = orderRepository.save(order);

        OrderResponse detail = orderService.getOrderForAdmin(saved.getId());

        assertEquals("CMD-2026-000310", detail.getOrderNumber());
        assertEquals(1, detail.getItems().size());
        assertEquals("Casque audio", detail.getItems().get(0).getDesignation());
    }

    @Test
    @DisplayName("Checkout restricts Stripe session to card payments")
    void testCheckout_StripeSessionUsesCardOnly() throws Exception {
        Session mockSession = mock(Session.class);
        when(mockSession.getId()).thenReturn("cs_test_card_only");
        when(mockSession.getUrl()).thenReturn("https://checkout.stripe.com/pay/cs_test_card_only");

        org.mockito.ArgumentCaptor<SessionCreateParams> paramsCaptor =
            org.mockito.ArgumentCaptor.forClass(SessionCreateParams.class);
        when(stripeClient.checkout().sessions().create(paramsCaptor.capture())).thenReturn(mockSession);

        when(catalogClient.getVariant(40L)).thenReturn(
            new CatalogVariantResponse(40L, "Chargeur USB-C", new BigDecimal("15.00"), new BigDecimal("20.00"), new BigDecimal("9.00"), 10, true)
        );

        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(40L, 1)));
        orderService.checkout(1L, null, request);

        SessionCreateParams params = paramsCaptor.getValue();
        assertTrue(params.getPaymentMethodTypes().contains(SessionCreateParams.PaymentMethodType.CARD));
        assertEquals(List.of(SessionCreateParams.PaymentMethodType.CARD), params.getPaymentMethodTypes());
        // Une facture Stripe pour chaque commande payee (lien enregistre par le webhook).
        assertTrue(params.getInvoiceCreation().getEnabled());
    }

    @Test
    @DisplayName("Checkout throws IllegalArgumentException when variant is not found in catalog")
    void testCheckout_VariantNotFound_ThrowsException() {
        when(catalogClient.getVariant(999L)).thenReturn(null);

        CheckoutItemRequest item = new CheckoutItemRequest(999L, 1);
        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(item));

        assertThrows(ConflictException.class, () -> orderService.checkout(1L, null, request));
    }

    @Test
    @DisplayName("Checkout rejects variant when catalog says it is unavailable")
    void testCheckout_VariantUnavailable_ThrowsException() {
        when(catalogClient.getVariant(77L)).thenReturn(
            new CatalogVariantResponse(77L, "Produit indisponible", new BigDecimal("50.00"), new BigDecimal("20.00"), new BigDecimal("35.00"), 0, false)
        );

        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.STANDARD,
            List.of(new CheckoutItemRequest(77L, 1)));

        assertThrows(ConflictException.class, () -> orderService.checkout(1L, null, request));
    }

    @Test
    @DisplayName("Checkout rejects quantity above available stock")
    void testCheckout_InsufficientStock_ThrowsException() {
        when(catalogClient.getVariant(88L)).thenReturn(
            new CatalogVariantResponse(88L, "Produit en stock limité", new BigDecimal("12.00"), new BigDecimal("20.00"), new BigDecimal("8.00"), 2, true)
        );

        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.STANDARD,
            List.of(new CheckoutItemRequest(88L, 3)));

        assertThrows(ConflictException.class, () -> orderService.checkout(1L, null, request));
    }

    @Test
    @DisplayName("Checkout preserves purchase price in order lines to freeze the margin")
    void testCheckout_FreezesPurchasePriceInOrderItem() {
        when(catalogClient.getVariant(99L)).thenReturn(
            new CatalogVariantResponse(99L, "Produit avec coût d'achat", new BigDecimal("90.00"), new BigDecimal("20.00"), new BigDecimal("60.00"), 10, true)
        );

        CheckoutRequest request = new CheckoutRequest(100L, DeliveryMode.STANDARD,
            List.of(new CheckoutItemRequest(99L, 2)));

        CheckoutResponse response = orderService.checkout(1L, null, request);

        Order savedOrder = orderRepository.findByOrderNumber(response.getOrderNumber()).orElseThrow();
        OrderItem item = savedOrder.getItems().get(0);
        assertEquals(new BigDecimal("60.00"), item.getPurchasePriceExclTax());
        assertEquals(new BigDecimal("180.00"), item.getSubTotalExclTax());
    }

    @Test
    @DisplayName("Webhook resolves payment method from injected Stripe client when metadata is absent")
    void testHandleStripeWebhook_ResolvesPaymentMethodViaInjectedClient() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000105");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_payment_intent_123");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_130\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_payment_intent_123\",\"object\":\"checkout.session\",\"payment_status\":\"paid\",\"payment_intent\":\"pi_test_123\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000105"), any(OrderPaidEvent.class)))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        PaymentIntent paymentIntent = mock(PaymentIntent.class);
        when(paymentIntent.getPaymentMethod()).thenReturn("pm_from_payment_intent");
        when(stripeClient.paymentIntents().retrieve("pi_test_123")).thenReturn(paymentIntent);
        when(stripePaymentMethodService.savePaymentMethod(1L, "pm_from_payment_intent", true)).thenReturn("pm_from_payment_intent");

        orderService.handleStripeWebhook(payload, sigHeader);

        verify(stripePaymentMethodService).savePaymentMethod(1L, "pm_from_payment_intent", true);
    }

    @Test
    @DisplayName("Webhook keeps payment method from raw metadata when session reconstruction drops it")
    void testHandleStripeWebhook_UsesMetadataPaymentMethodFromRawPayload() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000106");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_metadata_123");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_131\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_metadata_123\",\"object\":\"checkout.session\",\"payment_status\":\"paid\",\"payment_intent\":\"pi_meta_123\",\"metadata\":{\"paymentMethodId\":\"pm_from_metadata\"}}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000106"), any(OrderPaidEvent.class)))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        when(stripePaymentMethodService.savePaymentMethod(1L, "pm_from_metadata", true)).thenReturn("pm_from_metadata");

        orderService.handleStripeWebhook(payload, sigHeader);

        verify(stripePaymentMethodService).savePaymentMethod(1L, "pm_from_metadata", true);
    }

    @Test
    @DisplayName("Webhook accepts async payment success events for deferred Stripe payments")
    void testHandleStripeWebhook_AsyncPaymentSucceeded() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000104");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_async_success");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_129\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.async_payment_succeeded\",\"data\":{\"object\":{\"id\":\"cs_test_async_success\",\"object\":\"checkout.session\",\"payment_status\":\"paid\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000104"), any(OrderPaidEvent.class)))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        orderService.handleStripeWebhook(payload, sigHeader);

        Order updated = orderRepository.findByStripeSessionId("cs_test_async_success").orElseThrow();
        assertEquals(OrderStatus.IN_PREPARATION, updated.getStatus());
        verify(kafkaTemplate).send(eq("order.paid"), eq("CMD-2026-000104"), any(OrderPaidEvent.class));
    }

    @Test
    @DisplayName("Paid-order event lists every order line, for the catalogue to take them out of the stock")
    void testHandleStripeWebhook_PublishesTheOrderLines() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000107");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_items");
        order.addItem(new OrderItem(order, 4L, "Logitech G915 TKL - Noir, AZERTY", new BigDecimal("166.76"),
            new BigDecimal("20.00"), new BigDecimal("130.00"), 2));
        order.addItem(new OrderItem(order, 7L, "Logitech MX Master 3S - Gris sidéral", new BigDecimal("91.71"),
            new BigDecimal("20.00"), new BigDecimal("55.00"), 1));
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_132\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.async_payment_succeeded\",\"data\":{\"object\":{\"id\":\"cs_test_items\",\"object\":\"checkout.session\",\"payment_status\":\"paid\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000107"), any(OrderPaidEvent.class)))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        orderService.handleStripeWebhook(payload, sigHeader);

        org.mockito.ArgumentCaptor<OrderPaidEvent> published = org.mockito.ArgumentCaptor.forClass(OrderPaidEvent.class);
        verify(kafkaTemplate).send(eq("order.paid"), eq("CMD-2026-000107"), published.capture());
        assertEquals(java.util.List.of(new OrderPaidEvent.Item(4L, 2), new OrderPaidEvent.Item(7L, 1)),
            published.getValue().items());
    }

    @Test
    @DisplayName("Webhook with valid signature marks order as IN_PREPARATION and stores invoice URL")
    void testHandleStripeWebhook_Success() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000099");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_success_123");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_123\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_success_123\",\"object\":\"checkout.session\",\"payment_status\":\"paid\",\"invoice\":\"in_test_123\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000099"), any(OrderPaidEvent.class)))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        Invoice invoice = mock(Invoice.class);
        when(invoice.getHostedInvoiceUrl()).thenReturn("https://invoice.stripe.com/invoice/test_123");
        // Par le StripeClient du service, comme en production : un mock de l'appel statique
        // Invoice.retrieve faisait passer ce test alors que la vraie cle n'etait jamais trouvee.
        when(stripeClient.invoices().retrieve("in_test_123")).thenReturn(invoice);

        orderService.handleStripeWebhook(payload, sigHeader);

        Order updated = orderRepository.findByStripeSessionId("cs_test_success_123").orElseThrow();
        assertEquals(OrderStatus.IN_PREPARATION, updated.getStatus());
        assertEquals("https://invoice.stripe.com/invoice/test_123", updated.getInvoiceUrl());
        verify(kafkaTemplate).send(eq("order.paid"), eq("CMD-2026-000099"), any(OrderPaidEvent.class));
    }

    @Test
    @DisplayName("Webhook is idempotent: does not republish Kafka event if order already IN_PREPARATION")
    void testHandleStripeWebhook_Idempotent() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000100");
        order.setStatus(OrderStatus.IN_PREPARATION);
        order.setStripeSessionId("cs_test_already_paid");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_124\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_already_paid\",\"object\":\"checkout.session\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());

        orderService.handleStripeWebhook(payload, sigHeader);

        verify(kafkaTemplate, never()).send(any(), any(), any());
    }

    @Test
    @DisplayName("Webhook ignores checkout.session.completed when payment_status is not paid")
    void testHandleStripeWebhook_IgnoresUnpaidSession() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000101");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_unpaid_123");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_125\",\"object\":\"event\",\"api_version\":\"2022-11-15\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_unpaid_123\",\"object\":\"checkout.session\",\"payment_status\":\"unpaid\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());

        orderService.handleStripeWebhook(payload, sigHeader);

        Order updated = orderRepository.findByStripeSessionId("cs_test_unpaid_123").orElseThrow();
        assertEquals(OrderStatus.NEW, updated.getStatus());
        verify(kafkaTemplate, never()).send(any(), any(), any());
    }

    @Test
    @DisplayName("Webhook processes a legacy Stripe API payload when payment_status is paid")
    void testHandleStripeWebhook_LegacyApiVersionIsHandled() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000102");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_legacy_123");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_126\",\"object\":\"event\",\"api_version\":\"2022-11-15\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_legacy_123\",\"object\":\"checkout.session\",\"payment_status\":\"paid\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000102"), any(OrderPaidEvent.class)))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        orderService.handleStripeWebhook(payload, sigHeader);

        Order updated = orderRepository.findByStripeSessionId("cs_test_legacy_123").orElseThrow();
        assertEquals(OrderStatus.IN_PREPARATION, updated.getStatus());
        verify(kafkaTemplate).send(eq("order.paid"), eq("CMD-2026-000102"), any(OrderPaidEvent.class));
    }

    @Test
    @DisplayName("Webhook with invalid signature throws IllegalArgumentException")
    void testHandleStripeWebhook_InvalidSignatureThrows() {
        String payload = "{\"id\":\"evt_127\",\"type\":\"checkout.session.completed\"}";
        String invalidSigHeader = "t=123456,v1=bad_signature";

        assertThrows(IllegalArgumentException.class, () -> orderService.handleStripeWebhook(payload, invalidSigHeader));
    }

    @Test
    @DisplayName("Webhook with Kafka send failure throws IllegalStateException and keeps order NEW")
    void testHandleStripeWebhook_SendFailureRollsBack() throws Exception {
        Order order = new Order();
        order.setUserId(1L);
        order.setOrderNumber("CMD-2026-000103");
        order.setStatus(OrderStatus.NEW);
        order.setStripeSessionId("cs_test_kafka_failure");
        orderRepository.save(order);

        String payload = "{\"id\":\"evt_128\",\"object\":\"event\",\"api_version\":\"" + com.stripe.Stripe.API_VERSION + "\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_test_kafka_failure\",\"object\":\"checkout.session\",\"payment_status\":\"paid\"}}}";
        String sigHeader = generateStripeSignature(payload, stripeProperties.getWebhookSecret());
        when(kafkaTemplate.send(eq("order.paid"), eq("CMD-2026-000103"), any(OrderPaidEvent.class)))
            .thenThrow(new RuntimeException("Kafka down"));

        assertThrows(IllegalStateException.class, () -> orderService.handleStripeWebhook(payload, sigHeader));

        Order updated = orderRepository.findByStripeSessionId("cs_test_kafka_failure").orElseThrow();
        assertEquals(OrderStatus.NEW, updated.getStatus());
    }

    private String generateStripeSignature(String payload, String secret) throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        String payloadToSign = timestamp + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hash = mac.doFinal(payloadToSign.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) {
            String h = Integer.toHexString(0xff & b);
            if (h.length() == 1) hex.append('0');
            hex.append(h);
        }
        return "t=" + timestamp + ",v1=" + hex;
    }

    @Test
    @DisplayName("Internal order lookup normalizes lowercase and surrounding whitespace")
    void testGetOrderByNumberForInternal_NormalizesCaseAndWhitespace() {
        Order order = new Order();
        order.setUserId(42L);
        order.setOrderNumber("CMD-2026-000101");
        order.setCreatedAt(Instant.parse("2026-11-12T10:00:00Z"));
        order.setStatus(OrderStatus.DELIVERED);
        orderRepository.save(order);

        OrderResponse result = orderService.getOrderByNumberForInternal("  cmd-2026-000101  ", 42L);

        assertEquals("CMD-2026-000101", result.getOrderNumber());
    }
}
