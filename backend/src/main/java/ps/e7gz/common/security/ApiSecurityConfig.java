package ps.e7gz.common.security;

import jakarta.servlet.DispatcherType;
import java.util.Arrays;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.CorsFilter;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.web.SecurityErrorHandlers;

/**
 * The security chain for {@code /api/**} (arch 09 section 1.1–1.2, arch 10 section 2.3). Stateless: no session and no
 * form login; every route is called with a Bearer token. The one cookie is the Venue / Admin refresh token, read only by
 * their refresh and logout operations, which check the request's Origin and {@link WebOrigins#CSRF_HEADER} themselves
 * (E7-22), so Spring's session-based CSRF token is not used.
 *
 * <ul>
 *   <li>Public operations (registration, phone OTP, login, refresh, logout, public discovery) need no token, and a
 *       Bearer header sent to them is ignored - an expired access token must not stop the refresh that replaces it.</li>
 *   <li>{@link #GUEST_OR_CUSTOMER_GETS} need no token either, but one that is sent is checked like anywhere else.</li>
 *   <li>Every other route needs a valid access JWT (HS512, {@link AccessTokenConfig}) whose subject is still active
 *       in the database ({@link SubjectJwtAuthenticationConverter}); otherwise 401 {@code UNAUTHENTICATED}.</li>
 *   <li>Each route group accepts only its own identity type ({@code typ}): a valid token of another type is 403
 *       {@code FORBIDDEN}.</li>
 *   <li>CORS only on the venue and admin routes, only for the configured web origins ({@link WebOrigins}).</li>
 * </ul>
 * Anything outside {@code /api/**} and the docs paths falls through to a last chain that denies it (Sprint 0 review
 * S-15), so a controller added outside {@code /api} is never public by accident.
 */
// Only in a servlet web application: the admin-bootstrap profile (E7-23) runs without a web server.
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Configuration(proxyBeanMethods = false)
public class ApiSecurityConfig {

    /** POST operations without a token (arch 09 section 3.1, section 2). Password reset: contract E7-54, built by E7-57. */
    static final String[] PUBLIC_POSTS = {
            "/api/v1/customer/auth/register",
            "/api/v1/customer/auth/otp/send",
            "/api/v1/customer/auth/verify-phone",
            "/api/v1/customer/auth/password-reset/request",
            "/api/v1/customer/auth/password-reset/complete",
            "/api/v1/customer/auth/login",
            "/api/v1/customer/auth/refresh",
            "/api/v1/customer/auth/logout",
            "/api/v1/venue/auth/login",
            "/api/v1/venue/auth/refresh",
            "/api/v1/venue/auth/logout",
            "/api/v1/admin/auth/login",
            "/api/v1/admin/auth/refresh",
            "/api/v1/admin/auth/logout"};

    /**
     * Public discovery (arch 09 section 3.2), as in the OpenAPI contract, and the current Terms and Privacy Policy that
     * the sign-up screen needs (PCR-013, E7-124).
     */
    static final String[] PUBLIC_GETS = {
            "/api/v1/customer/legal",
            "/api/v1/customer/areas",
            "/api/v1/customer/venues",
            "/api/v1/customer/venues/*",
            "/api/v1/customer/find-available"};

    /**
     * Readable by a guest, and by a signed-in Customer as themself: a Venue's Reviews leave out the authors the reader
     * blocked (PCR-014; guests: PO decision 2 Dec 2026, E7-128). Not in {@link #PUBLIC_GETS}, where the token is
     * ignored: an expired token must be 401, so the app refreshes it, not a guest read that shows blocked authors.
     */
    static final String[] GUEST_OR_CUSTOMER_GETS = {"/api/v1/customer/venues/*/reviews"};

    /**
     * The management port (arch 11 section 5; E7-100): metrics and health without a token, for the monitoring network
     * only - {@code management.server.address} keeps it on this machine by default. Decided by the port the request
     * came in on, so on the public port {@code /actuator/**} still meets the chain below that denies it. When both are
     * one port nothing is opened.
     */
    @Bean
    @Order(0)
    SecurityFilterChain managementPortSecurityFilterChain(HttpSecurity http, Environment environment) throws Exception {
        return http.securityMatcher(request -> onManagementPort(request.getLocalPort(), environment))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.requestMatchers(HttpMethod.GET, "/actuator/prometheus", "/actuator/health")
                        .permitAll().anyRequest().denyAll())
                .build();
    }

    /** Both are set by Spring Boot when the servers have started. */
    private static boolean onManagementPort(int port, Environment environment) {
        Integer management = environment.getProperty("local.management.port", Integer.class);
        return management != null && management == port
                && !management.equals(environment.getProperty("local.server.port", Integer.class));
    }

    @Bean
    @Order(1)
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, SecurityErrorHandlers errors, JwtDecoder accessTokenDecoder,
                                               ObjectProvider<ActiveSubjectCheck> activeSubjectChecks,
                                               WebOrigins webOrigins) throws Exception {
        SubjectJwtAuthenticationConverter subjects =
                new SubjectJwtAuthenticationConverter(activeSubjectChecks.orderedStream());
        return http.securityMatcher("/api/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .addFilterAt(webOrigins.corsFilter(errors.corsProcessor()), CorsFilter.class)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, PUBLIC_POSTS).permitAll()
                        .requestMatchers(HttpMethod.GET, PUBLIC_GETS).permitAll()
                        .requestMatchers(HttpMethod.GET, GUEST_OR_CUSTOMER_GETS).access(AuthorizationManagers.anyOf(
                                AuthenticatedAuthorizationManager.anonymous(),
                                AuthorityAuthorizationManager.hasAuthority(audience(AuthSubjectType.CUSTOMER))))
                        .requestMatchers("/api/v1/customer/**").hasAuthority(audience(AuthSubjectType.CUSTOMER))
                        .requestMatchers("/api/v1/venue/**").hasAuthority(audience(AuthSubjectType.VENUE))
                        .requestMatchers("/api/v1/admin/**").hasAuthority(audience(AuthSubjectType.ADMIN))
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .bearerTokenResolver(ignoredOnPublicRoutes())
                        .authenticationEntryPoint(errors.authenticationEntryPoint())
                        .accessDeniedHandler(errors.accessDeniedHandler())
                        .jwt(jwt -> jwt.decoder(accessTokenDecoder).jwtAuthenticationConverter(subjects)))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(errors.authenticationEntryPoint())
                        .accessDeniedHandler(errors.accessDeniedHandler()))
                .build();
    }

    private static String audience(AuthSubjectType type) {
        return SubjectAuthentication.authorityFor(type);
    }

    /** The standard {@code Authorization: Bearer} resolver, except on the public operations above. */
    static BearerTokenResolver ignoredOnPublicRoutes() {
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        RequestMatcher publicRoutes = new OrRequestMatcher(Stream.concat(
                Arrays.stream(PUBLIC_POSTS).<RequestMatcher>map(path -> paths.matcher(HttpMethod.POST, path)),
                Arrays.stream(PUBLIC_GETS).<RequestMatcher>map(path -> paths.matcher(HttpMethod.GET, path))).toList());
        DefaultBearerTokenResolver standard = new DefaultBearerTokenResolver();
        return request -> publicRoutes.matches(request) ? null : standard.resolve(request);
    }

    /**
     * API documentation and operations endpoints: denied to everyone (401). Nothing in the repository calls them at
     * runtime; the contract is generated in tests without the security chain ({@code pnpm api:gen}). Arch 12
     * section 1 lists {@code /actuator/health/liveness|readiness} for deployment probes: open them here when the
     * deployment task configures the probes.
     */
    static final String[] DOCS_AND_OPERATIONS = {
            "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
            "/swagger-ui.html", "/swagger-ui/**",
            "/actuator", "/actuator/**"};

    @Bean
    @Order(2)
    SecurityFilterChain docsAndOperationsSecurityFilterChain(HttpSecurity http, SecurityErrorHandlers errors)
            throws Exception {
        return http.securityMatcher(DOCS_AND_OPERATIONS)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(errors.authenticationEntryPoint())
                        .accessDeniedHandler(errors.accessDeniedHandler()))
                .build();
    }

    /**
     * Everything else: denied (401), whatever token is sent (Sprint 0 review S-15). The servlet container's error
     * dispatch to {@code /error} still passes, so a failure on an allowed route keeps its own status and body.
     */
    @Bean
    @Order(3)
    SecurityFilterChain denyEverythingElseSecurityFilterChain(HttpSecurity http, SecurityErrorHandlers errors)
            throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(errors.authenticationEntryPoint())
                        .accessDeniedHandler(errors.accessDeniedHandler()))
                .build();
    }
}
