package com.ecommerce.support.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The support service finds the customer of a ticket in user-service, with
 * the service key in the header user-service actually reads. With the wrong
 * header name, every lookup was refused and tickets had no user id.
 */
class UserIdentityClientTest {

    private static final String SUBJECT = "b74ba615-84cb-4cc5-93e7-d658b3bede00";

    private HttpServer userService;
    private final AtomicReference<String> receivedKey = new AtomicReference<>();

    @BeforeEach
    void startUserService() throws IOException {
        userService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        userService.createContext("/api/internal/users/by-subject/", exchange -> {
            String key = exchange.getRequestHeaders().getFirst("X-MCP-Service-Key");
            receivedKey.set(key);
            // Comme InternalReadSecurityConfig : sans la bonne cle dans le bon en-tete, refus.
            boolean allowed = "the-key".equals(key);
            byte[] body = allowed
                    ? ("{\"id\":2,\"subject\":\"" + SUBJECT + "\",\"email\":\"w@x.fr\",\"firstName\":\"W\"}")
                            .getBytes(StandardCharsets.UTF_8)
                    : new byte[0];
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(allowed ? 200 : 403, allowed ? body.length : -1);
            if (allowed) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        userService.start();
    }

    @AfterEach
    void stopUserService() {
        userService.stop(0);
    }

    @Test
    void shouldSendTheKeyInTheHeaderUserServiceReads() {
        UserIdentityClient client = new UserIdentityClient(RestClient.builder(),
                "http://127.0.0.1:" + userService.getAddress().getPort(), "the-key");

        assertThat(client.resolveUserIdBySubject(SUBJECT)).contains(2L);
        assertThat(receivedKey.get()).isEqualTo("the-key");
    }

    @Test
    void shouldFindNoUserWhenUserServiceRefuses() {
        UserIdentityClient client = new UserIdentityClient(RestClient.builder(),
                "http://127.0.0.1:" + userService.getAddress().getPort(), "wrong-key");

        assertThat(client.resolveUserIdBySubject(SUBJECT)).isEmpty();
    }
}
