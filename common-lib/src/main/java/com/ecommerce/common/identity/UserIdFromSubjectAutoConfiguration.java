package com.ecommerce.common.identity;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Turns {@link UserIdFromSubjectFilter} on in the services that ask for it:
 *
 * <pre>
 * ecommerce.identity.user-id-from-subject: true
 * services.user-service.uri: http://user-service:8082
 * mcp.internal-read-key: ${MCP_USERS_READ_KEY}
 * </pre>
 *
 * Off by default: user-service resolves identities itself, and the services
 * that work with the subject (support, notifications) do not need it.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "ecommerce.identity.user-id-from-subject", havingValue = "true")
public class UserIdFromSubjectAutoConfiguration {

    @Bean
    public UserDirectoryClient userDirectoryClient(
            RestClient.Builder builder,
            @Value("${services.user-service.uri:http://localhost:8082}") String userServiceUri,
            @Value("${mcp.internal-read-key:}") String serviceKey) {
        // Delais courts : la recherche se fait a chaque nouvelle connexion d'un client, dans sa requete.
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        return new UserDirectoryClient(builder.requestFactory(requestFactory), userServiceUri, serviceKey);
    }

    @Bean
    public FilterRegistrationBean<UserIdFromSubjectFilter> userIdFromSubjectFilter(UserDirectoryClient directory) {
        FilterRegistrationBean<UserIdFromSubjectFilter> registration =
                new FilterRegistrationBean<>(new UserIdFromSubjectFilter(directory));
        // Avant tout le reste : les controleurs et les autres filtres voient deja le bon X-User-Id.
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
