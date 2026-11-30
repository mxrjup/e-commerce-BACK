package com.ecommerce.order.client;

import java.math.BigDecimal;
import java.time.Duration;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Lit les frais de port et le montant minimum reglés dans le back-office (Paramètres), par la route
 * publique de user-service. Lus a chaque commande : un changement vaut tout de suite, sans cache a vider.
 */
@Component
public class StoreSettingsClient {

    /** Ce que la commande utilise des reglages de la boutique. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ShippingSettings(
        BigDecimal standardShippingFee,
        BigDecimal expressShippingFee,
        BigDecimal freeShippingThreshold,
        BigDecimal minimumOrderAmount
    ) {
    }

    private final RestClient restClient;

    public StoreSettingsClient(@Value("${services.user-service.uri:http://localhost:8082}") String userServiceUri) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.restClient = RestClient.builder().baseUrl(userServiceUri).requestFactory(requestFactory).build();
    }

    public ShippingSettings shippingSettings() {
        ShippingSettings settings = restClient.get().uri("/api/v1/store-settings").retrieve().body(ShippingSettings.class);
        if (settings == null || settings.standardShippingFee() == null || settings.expressShippingFee() == null
            || settings.freeShippingThreshold() == null || settings.minimumOrderAmount() == null) {
            throw new IllegalStateException("Réglages de livraison incomplets dans user-service");
        }
        return settings;
    }
}
