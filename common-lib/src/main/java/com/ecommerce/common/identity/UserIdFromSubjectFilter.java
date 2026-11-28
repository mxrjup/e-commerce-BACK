package com.ecommerce.common.identity;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives a service the internal id of the logged-in user in {@code X-User-Id}.
 *
 * <p>The gateway removes any {@code X-User-Id} a client sends, and forwards
 * only {@code X-Auth-Subject}, the subject of the validated Keycloak token.
 * Services that work with the internal id (order-service, cart-service) never
 * received it: every logged-in order was refused, and every logged-in cart
 * was a guest cart. This filter looks the subject up in user-service and sets
 * {@code X-User-Id} from it, so their controllers keep reading the same header.
 *
 * <p>A request without subject is left as it is (a guest, or a call from
 * another service). A subject user-service cannot resolve leaves no
 * {@code X-User-Id}: never a value the client chose.
 */
public class UserIdFromSubjectFilter extends OncePerRequestFilter {

    public static final String SUBJECT_HEADER = "X-Auth-Subject";
    public static final String USER_ID_HEADER = "X-User-Id";

    private final UserDirectoryClient directory;

    public UserIdFromSubjectFilter(UserDirectoryClient directory) {
        this.directory = directory;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String subject = request.getHeader(SUBJECT_HEADER);
        if (subject == null || subject.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        chain.doFilter(new WithUserId(request, directory.idOf(subject.trim())), response);
    }

    /** The request with {@code X-User-Id} replaced by the resolved id, or removed when there is none. */
    private static final class WithUserId extends HttpServletRequestWrapper {

        private final String userId;

        WithUserId(HttpServletRequest request, Optional<Long> userId) {
            super(request);
            this.userId = userId.map(String::valueOf).orElse(null);
        }

        private static boolean isUserId(String name) {
            return USER_ID_HEADER.equalsIgnoreCase(name);
        }

        @Override
        public String getHeader(String name) {
            return isUserId(name) ? userId : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (!isUserId(name)) {
                return super.getHeaders(name);
            }
            return userId == null ? Collections.emptyEnumeration() : Collections.enumeration(Set.of(userId));
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>();
            Collections.list(super.getHeaderNames()).stream().filter(name -> !isUserId(name)).forEach(names::add);
            if (userId != null) {
                names.add(USER_ID_HEADER);
            }
            return Collections.enumeration(names);
        }
    }
}
