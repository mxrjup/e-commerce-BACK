package com.ecommerce.order.client;

/** An address of the customer's address book (user-service), as copied into an order. */
public record ShippingAddress(String recipient, String street, String complement,
        String zipCode, String city, String country) {
}
