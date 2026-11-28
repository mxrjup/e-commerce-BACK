package com.ecommerce.common.identity;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Finds the internal id of a user from the subject of its Keycloak token,
 * through the internal read API of user-service
 * ({@code GET /api/internal/users/by-subject/{subject}}, service key in
 * {@code X-MCP-Service-Key}, like mcp-service and notification-service).
 *
 * <p>The id of a subject never changes once the user exists: a found id is
 * kept in memory, so a customer costs one call per service instance. A
 * subject not found, or a call that fails, is not kept: the next request asks
 * again.
 */
public class UserDirectoryClient {

    /** The header user-service reads the service key from (InternalReadSecurityConfig). */
    public static final String KEY_HEADER = "X-MCP-Service-Key";

    private static final Logger LOGGER = LoggerFactory.getLogger(UserDirectoryClient.class);

    private final RestClient restClient;
    private final String serviceKey;
    private final Map<String, Long> idsBySubject = new ConcurrentHashMap<>();

    /** @param builder with its timeouts already set (see {@link UserIdFromSubjectAutoConfiguration}) */
    public UserDirectoryClient(RestClient.Builder builder, String userServiceUri, String serviceKey) {
        this.restClient = builder.baseUrl(userServiceUri).build();
        this.serviceKey = serviceKey;
    }

    /** The internal id of this subject, empty when user-service does not know it or cannot answer. */
    public Optional<Long> idOf(String subject) {
        if (subject == null || subject.isBlank()) {
            return Optional.empty();
        }
        Long known = idsBySubject.get(subject);
        if (known != null) {
            return Optional.of(known);
        }
        if (serviceKey == null || serviceKey.isBlank()) {
            LOGGER.warn("No service key (mcp.internal-read-key): the user id of subject {} cannot be found", subject);
            return Optional.empty();
        }
        try {
            UserIdentity user = restClient.get()
                    .uri("/api/internal/users/by-subject/{subject}", subject)
                    .header(KEY_HEADER, serviceKey)
                    .retrieve()
                    .body(UserIdentity.class);
            if (user == null || user.id() == null) {
                return Optional.empty();
            }
            idsBySubject.put(subject, user.id());
            return Optional.of(user.id());
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                // Le compte n'existe pas encore cote user-service : il y est cree a sa premiere requete.
                LOGGER.info("Subject {} unknown to user-service", subject);
            } else {
                LOGGER.warn("user-service refused the lookup of subject {}: {}", subject, e.getStatusCode());
            }
            return Optional.empty();
        } catch (RestClientException e) {
            LOGGER.warn("user-service unreachable to find subject {}: {}", subject, e.getMessage());
            return Optional.empty();
        }
    }

    private record UserIdentity(Long id) {
    }
}
