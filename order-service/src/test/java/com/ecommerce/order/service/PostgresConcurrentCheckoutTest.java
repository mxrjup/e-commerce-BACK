package com.ecommerce.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ecommerce.order.client.CatalogClient;
import com.ecommerce.order.client.CatalogVariantResponse;
import com.ecommerce.order.client.ShippingAddress;
import com.ecommerce.order.client.StoreSettingsClient;
import com.ecommerce.order.client.UserAddressClient;
import com.ecommerce.order.dto.CheckoutItemRequest;
import com.ecommerce.order.dto.CheckoutRequest;
import com.ecommerce.order.dto.CheckoutResponse;
import com.ecommerce.order.entity.DeliveryMode;
import com.ecommerce.order.support.DockerRequiredInCi;
import com.stripe.StripeClient;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Audit A-02 : dix commandes passees au meme moment. Avant, le numero etait le dernier + 1 : la plupart
 * obtenaient le meme numero et echouaient (8 sur 10 lors de l'audit). Sur PostgreSQL, avec les migrations
 * Flyway et la validation du schema de la production, puisque H2 ne reproduit ni la sequence ni les verrous.
 */
@ExtendWith(DockerRequiredInCi.class)
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
class PostgresConcurrentCheckoutTest {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private static final int CUSTOMERS = 10;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired private OrderService orderService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @MockBean(answer = Answers.RETURNS_DEEP_STUBS) private StripeClient stripeClient;
    @MockBean private KafkaTemplate<String, Object> kafkaTemplate;
    @MockBean private CatalogClient catalogClient;
    @MockBean private UserAddressClient userAddressClient;
    @MockBean private StoreSettingsClient storeSettingsClient;
    @MockBean private StripeCustomerService stripeCustomerService;
    @MockBean private StripePaymentMethodService stripePaymentMethodService;

    @AfterEach
    void emptyTheOrders() {
        jdbcTemplate.update("DELETE FROM ligne_commande");
        jdbcTemplate.update("DELETE FROM commande");
    }

    @Test
    void tenSimultaneousCheckoutsAllSucceedWithDistinctNumbers() throws Exception {
        when(userAddressClient.findAddress(anyLong(), anyLong())).thenReturn(Optional.of(
            new ShippingAddress("Camille Durand", "1 rue de la Paix", null, "75002", "Paris", "France")));
        when(storeSettingsClient.shippingSettings()).thenReturn(new StoreSettingsClient.ShippingSettings(
            new BigDecimal("4.90"), new BigDecimal("9.90"), new BigDecimal("50.00"), BigDecimal.ZERO));
        when(catalogClient.getVariant(5L)).thenReturn(new CatalogVariantResponse(
            5L, "Souris - Noir", new BigDecimal("40.00"), new BigDecimal("20.00"), new BigDecimal("25.00"), 1000, true));
        Session session = mock(Session.class);
        when(session.getId()).thenReturn("cs_test_concurrent");
        when(session.getUrl()).thenReturn("https://checkout.stripe.com/c/pay/cs_test_concurrent");
        when(stripeClient.checkout().sessions().create(any(SessionCreateParams.class))).thenReturn(session);

        ExecutorService pool = Executors.newFixedThreadPool(CUSTOMERS);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<CheckoutResponse>> checkouts = new ArrayList<>();
        for (long customer = 1; customer <= CUSTOMERS; customer++) {
            long userId = customer;
            checkouts.add(pool.submit(() -> {
                go.await();
                return orderService.checkout(userId, null,
                    new CheckoutRequest(100L, DeliveryMode.STANDARD, List.of(new CheckoutItemRequest(5L, 1))));
            }));
        }
        go.countDown();

        List<String> numbers = new ArrayList<>();
        for (Future<CheckoutResponse> checkout : checkouts) {
            numbers.add(checkout.get(30, TimeUnit.SECONDS).getOrderNumber());
        }
        pool.shutdown();

        assertThat(numbers).doesNotHaveDuplicates().hasSize(CUSTOMERS);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM commande", Long.class)).isEqualTo(CUSTOMERS);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM commande WHERE stripe_session_id = 'cs_test_concurrent'", Long.class)).isEqualTo(CUSTOMERS);
    }
}
