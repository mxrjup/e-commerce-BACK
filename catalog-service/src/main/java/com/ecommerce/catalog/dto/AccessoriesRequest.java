package com.ecommerce.catalog.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * The whole list of the accessories of a product: the ones left out are
 * removed. Duplicates are ignored, and there is no order to keep, the
 * storefront sorts them by title.
 */
public record AccessoriesRequest(
        @NotNull(message = "productIds is required, [] to remove every accessory")
        List<@NotNull(message = "productIds must not contain null") Long> productIds) {
}
