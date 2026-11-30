package com.ecommerce.order.service;

import java.math.BigDecimal;

import org.springframework.stereotype.Service;

import com.ecommerce.order.client.StoreSettingsClient.ShippingSettings;
import com.ecommerce.order.entity.DeliveryMode;

/**
 * Les frais de port d'une commande. Standard, express et le seuil de gratuite viennent des Paramètres
 * du back-office ; le point relais et le retrait magasin n'y sont pas reglables et restent fixes.
 */
@Service
public class ShippingService {

    static final BigDecimal RELAY_POINT_FEE = new BigDecimal("3.50");

    public BigDecimal calculateShippingCost(DeliveryMode mode, BigDecimal subTotalInclTax, ShippingSettings settings) {
        if (mode == null) {
            throw new IllegalArgumentException("Delivery mode is required");
        }

        return switch (mode) {
            case CLICK_AND_COLLECT -> BigDecimal.ZERO;
            case RELAY_POINT -> RELAY_POINT_FEE;
            case STANDARD -> subTotalInclTax != null && subTotalInclTax.compareTo(settings.freeShippingThreshold()) >= 0
                ? BigDecimal.ZERO
                : settings.standardShippingFee();
            case EXPRESS -> settings.expressShippingFee();
        };
    }
}
