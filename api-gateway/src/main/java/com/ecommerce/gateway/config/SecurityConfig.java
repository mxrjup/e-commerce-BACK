package com.ecommerce.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

/**
 * Where the public API decides who may call what.
 *
 * <p>The services behind the gateway are not reachable from outside, so these
 * rules are the single place where a route becomes public, authenticated or
 * reserved to the back-office.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    private final List<String> allowedOrigins;

    public SecurityConfig(@Value("${gateway.cors.allowed-origins}") List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    /**
     * The MCP transport carries its own tokens ({@code Bearer mcp_...}), which
     * are not Keycloak JWTs: the resource server below would reject them as
     * malformed before the request reached anyone. This chain, matched first,
     * lets that traffic through untouched, and mcp-service checks the token
     * (M03). Its paths are nothing else: the MCP back-office API lives under
     * {@code /api/admin/mcp/**}, guarded by the main chain.
     */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public SecurityWebFilterChain mcpTransportFilterChain(ServerHttpSecurity http) {
        return http
                .securityMatcher(ServerWebExchangeMatchers.pathMatchers("/mcp", "/mcp/**", "/sse"))
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .build();
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ErrorResponseWriter errors) {
        return http
                // API sans session ni cookie : le jeton porte l'identite.
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // Les metriques pour Prometheus (D06) : jamais publiques, l'Ingress n'ouvre que /api et /auth.
                        .pathMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        // Le panier accepte les invites (P01) : un jeton est
                        // facultatif, et l'identite est injectee quand il y en a un.
                        .pathMatchers("/api/cart/**").permitAll()
                        // Parcourir le catalogue ne demande pas de compte. En
                        // lecture seulement : rien d'autre n'y est public.
                        .pathMatchers(HttpMethod.GET, "/api/catalog/**").permitAll()
                        // Stripe doit pouvoir appeler le webhook sans bearer token,
                        // mais uniquement pour cette route et ce verbe.
                        .pathMatchers(HttpMethod.POST, "/api/orders/webhook").permitAll()
                        // Permettre aux utilisateurs non connectés de pouvoir voir les frais de port,
                        // ainsi que les mentions légales.
                        .pathMatchers(HttpMethod.GET, "/api/v1/store-settings").permitAll()
                        // Les comptes du back-office (U04) : creer un collaborateur
                        // ou changer un role est reserve aux administrateurs. Avant
                        // la regle generale, la premiere qui correspond l'emporte.
                        .pathMatchers("/api/admin/users/collaborators/**").hasRole("admin")
                        // Les jetons MCP (M03) ouvrent les donnees de la boutique a un
                        // client exterieur : reserve aux administrateurs, comme le
                        // panneau MCP du back-office (M04).
                        .pathMatchers("/api/admin/mcp/**").hasRole("admin")
                        // Audit A-03 : les Parametres (frais de port, minimum de commande, mentions
                        // legales) sont reserves aux administrateurs, comme la page du back-office.
                        // Le @PreAuthorize du service Utilisateurs ne s'applique pas (pas de
                        // securite par methode) : la gateway est la seule barriere.
                        .pathMatchers("/api/admin/store-settings", "/api/admin/store-settings/**").hasRole("admin")
                        // « admin » inclut « collaborator » cote Keycloak ; les deux
                        // sont listes pour ne pas dependre de ce composite.
                        .pathMatchers("/api/admin/**").hasAnyRole("collaborator", "admin")
                        // Tout le reste exige un jeton valide : on refuse par defaut.
                        .anyExchange().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(errors::unauthorized)
                        .accessDeniedHandler(errors::forbidden)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(errors::unauthorized)
                        .accessDeniedHandler(errors::forbidden))
                .build();
    }

    private Converter<Jwt, Mono<AbstractAuthenticationToken>> jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return new ReactiveJwtAuthenticationConverterAdapter(converter);
    }

    private CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        // X-Session-Token porte le panier invite : le navigateur doit pouvoir
        // l'envoyer et le relire.
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Session-Token",
                "Accept", "Mcp-Session-Id", "MCP-Protocol-Version", "Last-Event-ID"));
        configuration.setExposedHeaders(List.of("X-Session-Token", "Mcp-Session-Id"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
