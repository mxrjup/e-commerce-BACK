package com.ecommerce.common.identity;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** The filter is on only in the services that ask for it (order-service, cart-service). */
class UserIdFromSubjectAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    RestClientAutoConfiguration.class, UserIdFromSubjectAutoConfiguration.class));

    @Test
    void shouldBeOffByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(UserDirectoryClient.class));
    }

    @Test
    void shouldRegisterTheFilterWhenAsked() {
        runner.withPropertyValues(
                        "ecommerce.identity.user-id-from-subject=true",
                        "services.user-service.uri=http://user-service:8082",
                        "mcp.internal-read-key=the-key")
                .run(context -> {
                    assertThat(context).hasSingleBean(UserDirectoryClient.class);
                    assertThat(context).hasBean("userIdFromSubjectFilter");
                });
    }
}
