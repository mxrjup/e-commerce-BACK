package com.ecommerce.order.service;

import com.ecommerce.common.event.OrderStatusChangedEvent;
import com.ecommerce.common.exception.BadRequestException;
import com.ecommerce.common.exception.ConflictException;
import com.ecommerce.common.exception.ResourceNotFoundException;
import com.ecommerce.common.kafka.KafkaTopics;
import com.ecommerce.order.dto.AdminOrderStatusRequest;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.entity.DeliveryMode;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderStatus;
import com.ecommerce.order.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Expedition et livraison depuis le back-office (bug 9 du test final). */
@ExtendWith(MockitoExtension.class)
class AdminOrderStatusTest {

    @Mock OrderRepository orderRepository;
    @Mock KafkaTemplate<String, Object> kafkaTemplate;
    @InjectMocks OrderService orderService;

    private Order order(OrderStatus status, DeliveryMode mode) {
        Order order = new Order();
        order.setId(6L);
        order.setUserId(2L);
        order.setOrderNumber("CMD-2026-000006");
        order.setStatus(status);
        order.setDeliveryMode(mode);
        when(orderRepository.findById(6L)).thenReturn(Optional.of(order));
        return order;
    }

    @Test
    void shipsAPaidOrderWithCarrierAndTrackingAndAnnouncesIt() {
        Order order = order(OrderStatus.IN_PREPARATION, DeliveryMode.STANDARD);

        OrderResponse response = orderService.changeStatusForAdmin(6L,
            new AdminOrderStatusRequest(OrderStatus.SHIPPED, "  Colissimo ", "6A123"));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(response.getCarrier()).isEqualTo("Colissimo");
        assertThat(response.getTrackingNumber()).isEqualTo("6A123");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.ORDER_STATUS_CHANGED), eq("CMD-2026-000006"), event.capture());
        OrderStatusChangedEvent sent = (OrderStatusChangedEvent) event.getValue();
        assertThat(sent.previousStatus()).isEqualTo("IN_PREPARATION");
        assertThat(sent.newStatus()).isEqualTo("SHIPPED");
        assertThat(sent.userId()).isEqualTo(2L);
    }

    @Test
    void refusesToShipWithoutTrackingExceptForStorePickup() {
        Order order = order(OrderStatus.IN_PREPARATION, DeliveryMode.EXPRESS);

        assertThatThrownBy(() -> orderService.changeStatusForAdmin(6L,
            new AdminOrderStatusRequest(OrderStatus.SHIPPED, "Chronopost", " ")))
            .isInstanceOf(BadRequestException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.IN_PREPARATION);
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());

        order.setDeliveryMode(DeliveryMode.CLICK_AND_COLLECT);
        orderService.changeStatusForAdmin(6L, new AdminOrderStatusRequest(OrderStatus.SHIPPED, null, null));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
    }

    @Test
    void marksAShippedOrderDeliveredWithoutTouchingTracking() {
        Order order = order(OrderStatus.SHIPPED, DeliveryMode.STANDARD);
        order.setCarrier("Colissimo");
        order.setTrackingNumber("6A123");

        orderService.changeStatusForAdmin(6L, new AdminOrderStatusRequest(OrderStatus.DELIVERED, null, null));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getTrackingNumber()).isEqualTo("6A123");
    }

    @Test
    void refusesEveryOtherStep() {
        Order order = order(OrderStatus.NEW, DeliveryMode.STANDARD);
        for (OrderStatus next : OrderStatus.values()) {
            assertThatThrownBy(() -> orderService.changeStatusForAdmin(6L,
                new AdminOrderStatusRequest(next, "Colissimo", "6A123")))
                .isInstanceOf(ConflictException.class);
        }
        order.setStatus(OrderStatus.IN_PREPARATION);
        for (OrderStatus next : new OrderStatus[] {OrderStatus.DELIVERED, OrderStatus.CANCELLED, OrderStatus.NEW}) {
            assertThatThrownBy(() -> orderService.changeStatusForAdmin(6L,
                new AdminOrderStatusRequest(next, "Colissimo", "6A123")))
                .isInstanceOf(ConflictException.class);
        }
        order.setStatus(OrderStatus.DELIVERED);
        assertThatThrownBy(() -> orderService.changeStatusForAdmin(6L,
            new AdminOrderStatusRequest(OrderStatus.SHIPPED, "Colissimo", "6A123")))
            .isInstanceOf(ConflictException.class);
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    @Test
    void unknownOrderIsA404() {
        when(orderRepository.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> orderService.changeStatusForAdmin(99L,
            new AdminOrderStatusRequest(OrderStatus.SHIPPED, "Colissimo", "6A123")))
            .isInstanceOf(ResourceNotFoundException.class);
    }
}
