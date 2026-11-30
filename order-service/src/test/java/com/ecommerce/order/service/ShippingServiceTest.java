package com.ecommerce.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.ecommerce.order.client.StoreSettingsClient.ShippingSettings;
import com.ecommerce.order.entity.DeliveryMode;

class ShippingServiceTest {

    /** Les valeurs historiques : les regles ne changent pas tant que le back-office ne les change pas. */
    private static final ShippingSettings SETTINGS = new ShippingSettings(
            new BigDecimal("4.90"), new BigDecimal("9.90"), new BigDecimal("50.00"), BigDecimal.ZERO);

    private ShippingService shippingService;

    @BeforeEach
    void setUp() {
        shippingService = new ShippingService();
    }

    @Test
    @DisplayName("Should throw IllegalArgumentException when delivery mode is null")
    void shouldThrowExceptionWhenModeIsNull() {
        assertThatThrownBy(() -> shippingService.calculateShippingCost(null, new BigDecimal("30.00"), SETTINGS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Delivery mode is required");
    }

    @Test
    @DisplayName("Click and collect should be free (0.00)")
    void shouldReturnZeroForClickAndCollect() {
        BigDecimal cost = shippingService.calculateShippingCost(DeliveryMode.CLICK_AND_COLLECT, new BigDecimal("10.00"), SETTINGS);
        assertThat(cost).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("Relay point should cost 3.50")
    void shouldReturn350ForRelayPoint() {
        BigDecimal cost = shippingService.calculateShippingCost(DeliveryMode.RELAY_POINT, new BigDecimal("20.00"), SETTINGS);
        assertThat(cost).isEqualByComparingTo(new BigDecimal("3.50"));
    }

    @Test
    @DisplayName("Standard delivery should cost 4.90 when subtotal is under 50.00")
    void shouldReturn490ForStandardUnderThreshold() {
        BigDecimal cost = shippingService.calculateShippingCost(DeliveryMode.STANDARD, new BigDecimal("49.99"), SETTINGS);
        assertThat(cost).isEqualByComparingTo(new BigDecimal("4.90"));
    }

    @Test
    @DisplayName("Standard delivery should be free when subtotal is 50.00 or above")
    void shouldReturnZeroForStandardAtOrAboveThreshold() {
        BigDecimal costExact = shippingService.calculateShippingCost(DeliveryMode.STANDARD, new BigDecimal("50.00"), SETTINGS);
        BigDecimal costAbove = shippingService.calculateShippingCost(DeliveryMode.STANDARD, new BigDecimal("120.00"), SETTINGS);

        assertThat(costExact).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(costAbove).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("Express delivery should cost 9.90")
    void shouldReturn990ForExpress() {
        BigDecimal cost = shippingService.calculateShippingCost(DeliveryMode.EXPRESS, new BigDecimal("150.00"), SETTINGS);
        assertThat(cost).isEqualByComparingTo(new BigDecimal("9.90"));
    }

    @Test
    @DisplayName("Standard, express and the free threshold follow the store settings")
    void followsTheStoreSettings() {
        ShippingSettings custom = new ShippingSettings(
                new BigDecimal("4.99"), new BigDecimal("9.99"), new BigDecimal("80.00"), new BigDecimal("10.00"));
        assertThat(shippingService.calculateShippingCost(DeliveryMode.STANDARD, new BigDecimal("79.99"), custom))
                .isEqualByComparingTo("4.99");
        assertThat(shippingService.calculateShippingCost(DeliveryMode.STANDARD, new BigDecimal("80.00"), custom))
                .isEqualByComparingTo("0");
        assertThat(shippingService.calculateShippingCost(DeliveryMode.EXPRESS, new BigDecimal("200.00"), custom))
                .isEqualByComparingTo("9.99");
    }
}
