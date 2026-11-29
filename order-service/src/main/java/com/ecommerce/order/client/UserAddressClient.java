package com.ecommerce.order.client;

import java.util.Optional;

public interface UserAddressClient {

    /**
     * This address of this customer. Empty when it does not exist or belongs to
     * someone else. Throws when user-service cannot answer: the order is then not
     * placed, rather than placed without knowing where to send it.
     */
    Optional<ShippingAddress> findAddress(Long userId, Long addressId);
}
