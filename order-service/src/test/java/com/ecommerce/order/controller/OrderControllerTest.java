package com.ecommerce.order.controller;

import com.ecommerce.order.client.ShippingAddress;
import com.ecommerce.order.dto.OrderDetailResponse;
import com.ecommerce.order.dto.OrderHistoryResponse;
import com.ecommerce.order.dto.SavePaymentMethodRequest;
import com.ecommerce.order.dto.SavedPaymentMethodResponse;
import com.ecommerce.order.service.OrderService;
import com.ecommerce.order.service.StripePaymentMethodService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OrderController.class)
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private OrderService orderService;

    @MockBean
    private StripePaymentMethodService stripePaymentMethodService;

    @Test
    @DisplayName("POST /api/orders/webhook returns 400 when Stripe-Signature header is missing")
    void testWebhook_MissingSignature_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/api/orders/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"evt_123\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(orderService);
    }

    @Test
    @DisplayName("POST /api/orders/webhook returns 200 when signature is present and service succeeds")
    void testWebhook_Success_ReturnsOk() throws Exception {
        String payload = "{\"id\":\"evt_123\"}";
        String signature = "t=123456,v1=valid_sig";

        doNothing().when(orderService).handleStripeWebhook(payload, signature);

        mockMvc.perform(post("/api/orders/webhook")
                        .header("Stripe-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk());

        verify(orderService).handleStripeWebhook(payload, signature);
    }

    @Test
    @DisplayName("GET /api/orders/payment-methods returns saved payment methods for the authenticated user")
    void testGetSavedPaymentMethods_ReturnsList() throws Exception {
        SavedPaymentMethodResponse response = new SavedPaymentMethodResponse();
        response.setId(12L);
        response.setStripePaymentMethodId("pm_123");
        response.setBrand("visa");
        response.setLast4("4242");
        response.setDefaultPaymentMethod(true);

        when(stripePaymentMethodService.getSavedPaymentMethods(42L)).thenReturn(List.of(response));

        mockMvc.perform(get("/api/orders/payment-methods")
                        .header("X-User-Id", "42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].stripePaymentMethodId").value("pm_123"))
                .andExpect(jsonPath("$[0].brand").value("visa"))
                .andExpect(jsonPath("$[0].defaultPaymentMethod").value(true));
    }

    @Test
    @DisplayName("POST /api/orders/payment-methods saves a new Stripe payment method and returns 201")
    void testSavePaymentMethod_ReturnsCreated() throws Exception {
        when(stripePaymentMethodService.savePaymentMethod(42L, "pm_789")).thenReturn("pm_789");

        mockMvc.perform(post("/api/orders/payment-methods")
                        .header("X-User-Id", "42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodId\":\"pm_789\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stripePaymentMethodId").value("pm_789"));

        verify(stripePaymentMethodService).savePaymentMethod(42L, "pm_789");
    }

    @Test
    @DisplayName("POST /api/orders/payment-methods/default sets the selected payment method as default")
    void testSetDefaultPaymentMethod_ReturnsOk() throws Exception {
        mockMvc.perform(post("/api/orders/payment-methods/default")
                        .header("X-User-Id", "42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentMethodId\":\"pm_123\"}"))
                .andExpect(status().isOk());

        verify(stripePaymentMethodService).setDefaultPaymentMethod(42L, "pm_123");
    }

    @Test
    @DisplayName("GET /api/orders/history returns the authenticated user orders")
    void testGetOrderHistory_ReturnsUserOrders() throws Exception {
        OrderHistoryResponse history = new OrderHistoryResponse(
            42L,
            "CMD-2026-000123",
            "PAID",
            "STANDARD",
            BigDecimal.valueOf(149.90),
            3,
            Instant.parse("2026-11-11T10:30:00Z"),
            "https://invoice.stripe.com/i/acct_test/inv_123"
        );

        when(orderService.getOrderHistory(42L)).thenReturn(List.of(history));

        mockMvc.perform(get("/api/orders/history")
                        .header("X-User-Id", 42L)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(42))
                .andExpect(jsonPath("$[0].orderNumber").value("CMD-2026-000123"))
                .andExpect(jsonPath("$[0].status").value("PAID"))
                .andExpect(jsonPath("$[0].deliveryMode").value("STANDARD"))
                .andExpect(jsonPath("$[0].itemCount").value(3))
                .andExpect(jsonPath("$[0].invoiceUrl").value("https://invoice.stripe.com/i/acct_test/inv_123"));

        verify(orderService).getOrderHistory(42L);
    }

    @Test
    @DisplayName("GET /api/orders/{id} returns the order detail for the authenticated user")
    void testGetOrderDetail_ReturnsOrderDetail() throws Exception {
        OrderDetailResponse detail = new OrderDetailResponse(
            42L,
            "CMD-2026-000123",
            "PAID",
            "STANDARD",
            BigDecimal.valueOf(149.90),
            BigDecimal.valueOf(149.90),
            Instant.parse("2026-11-11T10:30:00Z"),
            "https://invoice.stripe.com/invoice/test_123",
            List.of(),
            5L,
            "Colissimo",
            "6A12345678901",
            new ShippingAddress("Wassim Ben Nacef", "4 place albert 1er", null, "34090", "Montpellier", "France")
        );

        when(orderService.getOrderDetail(42L, 42L)).thenReturn(detail);

        mockMvc.perform(get("/api/orders/42")
                        .header("X-User-Id", 42L)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.orderNumber").value("CMD-2026-000123"))
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.deliveryMode").value("STANDARD"))
                .andExpect(jsonPath("$.invoiceUrl").value("https://invoice.stripe.com/invoice/test_123"))
                .andExpect(jsonPath("$.shippingAddressId").value(5))
                .andExpect(jsonPath("$.carrier").value("Colissimo"))
                .andExpect(jsonPath("$.trackingNumber").value("6A12345678901"))
                .andExpect(jsonPath("$.shippingAddress.street").value("4 place albert 1er"))
                .andExpect(jsonPath("$.shippingAddress.city").value("Montpellier"));

        verify(orderService).getOrderDetail(42L, 42L);
    }
}
