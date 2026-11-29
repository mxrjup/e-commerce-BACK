package com.ecommerce.order.client;

import com.ecommerce.order.entity.Order;

/** An address of the customer's address book (user-service), as copied into an order. */
public record ShippingAddress(String recipient, String street, String complement,
        String zipCode, String city, String country) {

    /** The address copied into this order at checkout; null for orders placed before it was kept. */
    public static ShippingAddress frozenIn(Order order) {
        if (order.getShippingCity() == null) {
            return null;
        }
        return new ShippingAddress(order.getShippingRecipient(), order.getShippingStreet(), order.getShippingComplement(),
                order.getShippingZipCode(), order.getShippingCity(), order.getShippingCountry());
    }
}
