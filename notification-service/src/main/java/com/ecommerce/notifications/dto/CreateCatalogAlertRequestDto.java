package com.ecommerce.notifications.dto;

import com.ecommerce.notifications.entity.CatalogAlertType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateCatalogAlertRequestDto {

    private Long productId;

    @NotNull(message = "variantId is required")
    private Long variantId;

    @NotNull(message = "alertType is required")
    private CatalogAlertType alertType;

    @DecimalMin(value = "0.01", message = "targetPriceExclTax must be greater than 0")
    private BigDecimal targetPriceExclTax;

    /** Display snapshot of the product page, optional: « Sony WH-1000XM5 - Argent ». */
    @jakarta.validation.constraints.Size(max = 255, message = "productName must be at most 255 characters")
    private String productName;

    @jakarta.validation.constraints.Size(max = 255, message = "productSlug must be at most 255 characters")
    @jakarta.validation.constraints.Pattern(regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$", message = "productSlug must be a slug")
    private String productSlug;

    @DecimalMin(value = "0", message = "vatRate must be between 0 and 100")
    @jakarta.validation.constraints.DecimalMax(value = "100", message = "vatRate must be between 0 and 100")
    private BigDecimal vatRate;
}