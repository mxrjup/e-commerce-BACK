package com.ecommerce.order.client;

import java.time.Duration;
import java.util.Optional;

import com.ecommerce.common.identity.UserDirectoryClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * Reads an address through the internal read API of user-service
 * ({@code GET /api/internal/users/{id}/addresses/{addressId}}), with the same
 * service key as the lookup of the user id ({@link UserDirectoryClient}).
 */
@Component
public class HttpUserAddressClient implements UserAddressClient {

    private final RestClient restClient;
    private final String serviceKey;

    public HttpUserAddressClient(
            @Value("${services.user-service.uri:http://localhost:8082}") String userServiceUri,
            @Value("${mcp.internal-read-key:}") String serviceKey) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.restClient = RestClient.builder()
                .baseUrl(userServiceUri)
                .requestFactory(requestFactory)
                .build();
        this.serviceKey = serviceKey;
    }

    @Override
    public Optional<ShippingAddress> findAddress(Long userId, Long addressId) {
        try {
            return Optional.ofNullable(restClient.get()
                    .uri("/api/internal/users/{id}/addresses/{addressId}", userId, addressId)
                    .header(UserDirectoryClient.KEY_HEADER, serviceKey)
                    .retrieve()
                    .body(ShippingAddress.class));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw new IllegalStateException("user-service refused to read address " + addressId + ": " + e.getStatusCode(), e);
        }
    }
}
