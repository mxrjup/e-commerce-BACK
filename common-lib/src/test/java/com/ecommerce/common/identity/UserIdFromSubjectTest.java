package com.ecommerce.common.identity;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The internal id of the logged-in user, found from the subject the gateway
 * forwards: what order-service and cart-service read in {@code X-User-Id}.
 */
class UserIdFromSubjectTest {

    private static final String SUBJECT = "b74ba615-84cb-4cc5-93e7-d658b3bede00";
    private static final String LOOKUP = "http://user-service:8082/api/internal/users/by-subject/" + SUBJECT;

    private MockRestServiceServer userService;
    private UserIdFromSubjectFilter filter;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        userService = MockRestServiceServer.bindTo(builder).build();
        filter = new UserIdFromSubjectFilter(new UserDirectoryClient(builder, "http://user-service:8082", "the-key"));
    }

    @Test
    void shouldSetTheUserIdOfTheSubject() throws Exception {
        userService.expect(once(), requestTo(LOOKUP))
                .andExpect(header("X-MCP-Service-Key", "the-key"))
                .andRespond(withSuccess("{\"id\":2,\"subject\":\"" + SUBJECT + "\",\"email\":\"w@x.fr\",\"firstName\":\"W\"}",
                        MediaType.APPLICATION_JSON));

        HttpServletRequest seen = run(request(SUBJECT, null));

        assertThat(seen.getHeader("X-User-Id")).isEqualTo("2");
        assertThat(seen.getHeader("x-user-id")).isEqualTo("2");
        assertThat(Collections.list(seen.getHeaders("X-User-Id"))).containsExactly("2");
        assertThat(Collections.list(seen.getHeaderNames())).contains("X-User-Id");
        userService.verify();
    }

    @Test
    void shouldAskUserServiceOnlyOncePerSubject() throws Exception {
        userService.expect(once(), requestTo(LOOKUP))
                .andRespond(withSuccess("{\"id\":2}", MediaType.APPLICATION_JSON));

        run(request(SUBJECT, null));
        HttpServletRequest seen = run(request(SUBJECT, null));

        assertThat(seen.getHeader("X-User-Id")).isEqualTo("2");
        userService.verify();
    }

    @Test
    void shouldNeverKeepAUserIdTheClientSent() throws Exception {
        userService.expect(once(), requestTo(LOOKUP)).andRespond(withSuccess("{\"id\":2}", MediaType.APPLICATION_JSON));

        assertThat(run(request(SUBJECT, "99")).getHeader("X-User-Id")).isEqualTo("2");
    }

    @Test
    void shouldLeaveNoUserIdWhenTheSubjectIsUnknownOrUserServiceFails() throws Exception {
        userService.expect(once(), requestTo(LOOKUP)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        userService.expect(once(), requestTo(LOOKUP)).andRespond(withServerError());

        HttpServletRequest unknown = run(request(SUBJECT, "99"));
        HttpServletRequest failed = run(request(SUBJECT, "99"));

        assertThat(unknown.getHeader("X-User-Id")).isNull();
        assertThat(Collections.list(unknown.getHeaders("X-User-Id"))).isEmpty();
        assertThat(Collections.list(unknown.getHeaderNames())).doesNotContain("X-User-Id");
        assertThat(failed.getHeader("X-User-Id")).isNull();
        userService.verify();
    }

    @Test
    void shouldLeaveARequestWithoutSubjectAsItIs() throws Exception {
        // Un invite, ou un autre service qui appelle directement : pas d'appel a user-service.
        assertThat(run(request(null, null)).getHeader("X-User-Id")).isNull();
        assertThat(run(request(null, "7")).getHeader("X-User-Id")).isEqualTo("7");
        userService.verify();
    }

    @Test
    void shouldNotCallUserServiceWithoutServiceKey() throws Exception {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer silent = MockRestServiceServer.bindTo(builder).build();
        UserIdFromSubjectFilter withoutKey =
                new UserIdFromSubjectFilter(new UserDirectoryClient(builder, "http://user-service:8082", ""));
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();

        withoutKey.doFilter(request(SUBJECT, null), new MockHttpServletResponse(),
                (req, res) -> seen.set((HttpServletRequest) req));

        assertThat(seen.get().getHeader("X-User-Id")).isNull();
        silent.verify();
    }

    private HttpServletRequest run(MockHttpServletRequest request) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return (HttpServletRequest) chain.getRequest();
    }

    private static MockHttpServletRequest request(String subject, String userId) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/history");
        if (subject != null) {
            request.addHeader("X-Auth-Subject", subject);
        }
        if (userId != null) {
            request.addHeader("X-User-Id", userId);
        }
        return request;
    }
}
