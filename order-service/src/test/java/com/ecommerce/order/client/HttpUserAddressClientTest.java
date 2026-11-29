package com.ecommerce.order.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpUserAddressClientTest {

    private HttpServer server;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> key = new AtomicReference<>();

    @BeforeEach
    void startUserService() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/internal/users", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            key.set(exchange.getRequestHeaders().getFirst("X-MCP-Service-Key"));
            int status;
            byte[] body;
            if (path.get().endsWith("/addresses/1")) {
                status = 200;
                body = ("{\"id\":1,\"recipient\":\"Wassim Ben Nacef\",\"street\":\"4 place albert 1er\",\"complement\":null,"
                        + "\"zipCode\":\"34090\",\"city\":\"Montpellier\",\"country\":\"France\"}").getBytes(StandardCharsets.UTF_8);
            } else if (path.get().endsWith("/addresses/2")) {
                status = 404;
                body = "{\"message\":\"Address not found for this user\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                status = 503;
                body = "{}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        server.start();
    }

    @AfterEach
    void stopUserService() {
        server.stop(0);
    }

    private HttpUserAddressClient client() {
        return new HttpUserAddressClient("http://127.0.0.1:" + server.getAddress().getPort(), "read-key");
    }

    @Test
    void readsTheAddressOfTheCustomerWithTheServiceKey() {
        assertThat(client().findAddress(7L, 1L)).contains(
                new ShippingAddress("Wassim Ben Nacef", "4 place albert 1er", null, "34090", "Montpellier", "France"));
        assertThat(path.get()).isEqualTo("/api/internal/users/7/addresses/1");
        assertThat(key.get()).isEqualTo("read-key");
    }

    @Test
    void findsNothingWhenTheAddressIsNotTheCustomers() {
        assertThat(client().findAddress(7L, 2L)).isEmpty();
    }

    @Test
    void failsWhenUserServiceCannotAnswer() {
        assertThatThrownBy(() -> client().findAddress(7L, 3L)).isInstanceOf(RuntimeException.class);
    }
}
