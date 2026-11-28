package com.ecommerce.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The waits of the routes that call slow services. The gateway waits 10 s by
 * default; a first order calls Stripe twice and takes longer, and the
 * customer then saw a 504 while the order had been created.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayTimeoutsTest {

    @Autowired
    private RouteLocator routes;

    @MockBean
    private ReactiveJwtDecoder jwtDecoder;

    @Test
    void shouldWaitLongerForTheOrders() {
        assertThat(metadataOf("orders").get("response-timeout")).isEqualTo(30000);
    }

    @Test
    void shouldKeepTheDefaultWaitElsewhere() {
        assertThat(metadataOf("catalog")).doesNotContainKey("response-timeout");
    }

    private java.util.Map<String, Object> metadataOf(String routeId) {
        Route route = routes.getRoutes().filter(r -> r.getId().equals(routeId)).blockFirst();
        assertThat(route).as("route %s", routeId).isNotNull();
        return route.getMetadata();
    }
}
