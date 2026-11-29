package com.ecommerce.order.dto;

import com.ecommerce.order.client.ShippingAddress;
import com.ecommerce.order.entity.Order;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record OrderDetailResponse(
    Long id,
    String orderNumber,
    String status,
    String deliveryMode,
    BigDecimal totalExclTax,
    BigDecimal totalInclTax,
    Instant createdAt,
    String invoiceUrl,
    List<OrderItemResponse> items,
    /** The address chosen at checkout, in the customer's address book (user-service); null if none. */
    Long shippingAddressId,
    /** Set when the back-office ships the order; null before. */
    String carrier,
    String trackingNumber,
    /** The address as it was when the order was placed; null for orders placed before it was kept. */
    ShippingAddress shippingAddress
) {
    public static OrderDetailResponse fromEntity(Order order) {
        return new OrderDetailResponse(
            order.getId(),
            order.getOrderNumber(),
            order.getStatus() != null ? order.getStatus().name() : null,
            order.getDeliveryMode() != null ? order.getDeliveryMode().name() : null,
            order.getTotalExclTax(),
            order.getTotalInclTax(),
            order.getCreatedAt(),
            order.getInvoiceUrl(),
            order.getItems() == null ? List.of() : order.getItems().stream()
                .map(OrderItemResponse::fromEntity)
                .toList(),
            order.getShippingAddressId(),
            order.getCarrier(),
            order.getTrackingNumber(),
            shippingAddressOf(order)
        );
    }

    private static ShippingAddress shippingAddressOf(Order order) {
        if (order.getShippingCity() == null) {
            return null;
        }
        return new ShippingAddress(order.getShippingRecipient(), order.getShippingStreet(), order.getShippingComplement(),
            order.getShippingZipCode(), order.getShippingCity(), order.getShippingCountry());
    }

    public record OrderItemResponse(
        Long id,
        Long variantId,
        String designation,
        BigDecimal unitPriceExclTax,
        BigDecimal vatRate,
        int quantity,
        BigDecimal subTotalExclTax,
        BigDecimal subTotalInclTax
    ) {
        public static OrderItemResponse fromEntity(com.ecommerce.order.entity.OrderItem item) {
            return new OrderItemResponse(
                item.getId(),
                item.getVariantId(),
                item.getDesignation(),
                item.getUnitPriceExclTax(),
                item.getVatRate(),
                item.getQuantity(),
                item.getSubTotalExclTax(),
                item.getSubTotalInclTax()
            );
        }
    }
}
