package com.ecommerce.order.service;

import com.ecommerce.order.client.CatalogClient;
import com.ecommerce.order.entity.DeliveryMode;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.entity.OrderStatus;
import com.ecommerce.order.repository.OrderRepository;
import com.stripe.StripeClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading orders that have lines, the way a request does: outside any test
 * transaction. {@code OrderServiceTest} runs inside one, which kept the lazy
 * lines readable and hid the {@code LazyInitializationException} that turned
 * every order list into a 500 in production.
 */
@SpringBootTest
class OrderReadsTest {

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

    private Order order;

    @BeforeEach
    void saveAnOrderWithLines() {
        Order fresh = new Order();
        fresh.setUserId(7L);
        fresh.setOrderNumber(orderService.generateOrderNumber());
        fresh.setStatus(OrderStatus.IN_PREPARATION);
        fresh.setDeliveryMode(DeliveryMode.STANDARD);
        fresh.setShippingAddressId(5L);
        fresh.setCarrier("Colissimo");
        fresh.setTrackingNumber("6A12345678901");
        fresh.setShippingRecipient("Wassim Ben Nacef");
        fresh.setShippingStreet("4 place albert 1er");
        fresh.setShippingZipCode("34090");
        fresh.setShippingCity("Montpellier");
        fresh.setShippingCountry("France");
        fresh.addItem(new OrderItem(fresh, 4L, "Logitech G915 TKL - Noir, AZERTY",
                new BigDecimal("166.76"), new BigDecimal("20.00"), 2));
        order = orderRepository.save(fresh);
    }

    @AfterEach
    void deleteIt() {
        orderRepository.deleteAll();
    }

    @Test
    void shouldListTheCustomerOrdersWithTheirLines() {
        assertThat(orderService.getOrderHistory(7L))
                .singleElement()
                .satisfies(history -> assertThat(history.itemCount()).isEqualTo(1));
    }

    @Test
    void shouldShowTheDetailOfAnOrderToItsCustomer() {
        var detail = orderService.getOrderDetail(7L, order.getId());
        assertThat(detail.items()).hasSize(1);
        // Les vraies donnees de livraison, que l'appli affichait inventees (n°17).
        assertThat(detail.shippingAddressId()).isEqualTo(5L);
        assertThat(detail.carrier()).isEqualTo("Colissimo");
        assertThat(detail.trackingNumber()).isEqualTo("6A12345678901");
        // L'adresse copiee a l'achat, qui ne bouge plus si le client change son carnet.
        assertThat(detail.shippingAddress().city()).isEqualTo("Montpellier");
        assertThat(detail.shippingAddress().complement()).isNull();
    }

    @Test
    void shouldShowNoAddressForAnOlderOrder() {
        order.setShippingCity(null);
        orderRepository.save(order);
        assertThat(orderService.getOrderDetail(7L, order.getId()).shippingAddress()).isNull();
    }

    @Test
    void shouldListAndShowTheOrdersInTheBackOffice() {
        assertThat(orderService.getOrdersForAdmin(null, null, null, null)).hasSize(1);
        assertThat(orderService.getOrderForAdmin(order.getId()).getItems()).hasSize(1);
        // Le back-office voit la meme adresse figee que le client.
        assertThat(orderService.getOrderForAdmin(order.getId()).getShippingAddress().street()).isEqualTo("4 place albert 1er");
    }

    @Test
    void shouldReadAnOrderForTheOtherServices() {
        assertThat(orderService.getOrderForInternal(order.getId(), 7L).getItems()).hasSize(1);
        assertThat(orderService.getOrderByNumberForInternal(order.getOrderNumber(), 7L).getItems()).hasSize(1);
    }
}
