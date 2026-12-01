package com.ecommerce.notifications.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Lit une variante dans l'API interne du catalogue, pour qu'une alerte ne s'appuie que sur des données du catalogue
 * (audit A-18 : variante inexistante acceptée, nom et lien fournis par le client stockés tels quels).
 */
@Component
public class CatalogVariantLookup {

    /** Ce dont une alerte a besoin d'une variante. */
    public record VariantInfo(Long productId, String productSlug, String designation, BigDecimal vatRate) {
    }

    private final RestClient restClient;

    public CatalogVariantLookup(@Value("${services.catalog-service.uri:http://localhost:8081}") String catalogUri) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(2000);
        requestFactory.setReadTimeout(3000);
        this.restClient = RestClient.builder().baseUrl(catalogUri).requestFactory(requestFactory).build();
    }

    /** La variante, vide si le catalogue ne la connaît pas ; 503 si le catalogue ne répond pas. */
    public Optional<VariantInfo> find(Long variantId) {
        try {
            return Optional.ofNullable(restClient.get()
                    .uri("/api/internal/catalog/variants/{id}", variantId)
                    .retrieve()
                    .body(VariantInfo.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog unavailable", e);
        }
    }
}
