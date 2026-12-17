package com.aisep.identity.infrastructure;

import com.aisep.identity.api.SessionState;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Session-cookie security for the API and the bundled UI (SDD 5.2, 15.3): CSRF with a readable
 * token cookie, strict security headers, Problem Details on 401/403, and authorization by session
 * state. Fine-grained permissions are added by the access module.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
            + "img-src 'self' data:; font-src 'self' data:; connect-src 'self'; object-src 'none'; "
            + "frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    static final String FULL = SessionState.FULL.authority();

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    CookieSerializer cookieSerializer(SecurityProperties properties) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName("AISEP_SESSION");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(properties.secureCookies());
        serializer.setSameSite("Lax");
        serializer.setCookiePath("/");
        return serializer;
    }

    /**
     * Same-origin only unless {@code aisep.security.allowed-origins} lists origins (SEC-11). Listed
     * origins may call the API with credentials; the session and CSRF cookies stay SameSite=Lax, so a
     * cross-site origin also needs to be same-site (for example a sibling subdomain) to send them.
     */
    static CorsConfigurationSource corsSource(SecurityProperties properties) {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        if (!properties.allowedOrigins().isEmpty()) {
            CorsConfiguration config = new CorsConfiguration();
            config.setAllowedOrigins(properties.allowedOrigins());
            config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
            config.setAllowedHeaders(List.of("Content-Type", "Accept", "X-XSRF-TOKEN", "X-Correlation-Id", "Idempotency-Key",
                    "If-Match", "Last-Event-ID"));
            config.setExposedHeaders(List.of("Location", "ETag", "X-Correlation-Id", "Retry-After", "Content-Disposition"));
            config.setAllowCredentials(true);
            config.setMaxAge(600L);
            source.registerCorsConfiguration("/api/**", config);
        }
        return source;
    }

    /**
     * {@code /actuator/prometheus}: an administrator's session, or {@code Authorization: Bearer} with
     * the scrape token from {@code AISEP_METRICS_TOKEN} for a monitoring system (NFR-OBS-02). Without a
     * configured token only administrators may read the metrics.
     */
    static AuthorizationManager<RequestAuthorizationContext> metricsAccess(SecurityProperties properties) {
        AuthorizationManager<RequestAuthorizationContext> admin = AuthorizationManagers.allOf(
                AuthorityAuthorizationManager.hasAuthority(FULL), AuthorityAuthorizationManager.hasRole("ADMIN"));
        byte[] token = properties.metricsToken().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return (authentication, context) -> {
            String header = context.getRequest().getHeader("Authorization");
            if (token.length >= 32 && header != null && header.startsWith("Bearer ")
                    && java.security.MessageDigest.isEqual(token, header.substring(7).getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                return new AuthorizationDecision(true);
            }
            return admin.authorize(authentication, context);
        };
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityProperties properties,
            SecurityContextRepository contextRepository, ProblemResponses problems, Clock clock) throws Exception {
        CookieCsrfTokenRepository csrfRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfRepository.setCookieCustomizer(c -> c.sameSite("Lax").secure(properties.secureCookies()).path("/"));

        http.cors(cors -> cors.configurationSource(corsSource(properties)))
                .securityContext(sc -> sc.securityContextRepository(contextRepository))
                .csrf(csrf -> csrf.csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(new SpaCsrfTokenRequestHandler()))
                .addFilterBefore(new AbsoluteTimeoutFilter(properties.sessionAbsolute(), clock), AuthorizationFilter.class)
                .addFilterBefore(new AdminCookie(problems), AuthorizationFilter.class)
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CSP))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN))
                        .frameOptions(frame -> frame.deny())
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy",
                                "camera=(), microphone=(), geolocation=(), payment=()")))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .exceptionHandling(e -> e.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/system/info", "/api/v1/system/about", "/api/v1/setup", "/api/v1/setup/**",
                                "/api/v1/auth/login", "/api/v1/auth/password/reset-available",
                                "/api/v1/auth/password/reset-request", "/api/v1/auth/password/reset")
                        .permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/api/v1/auth/me", "/api/v1/auth/logout").authenticated()
                        .requestMatchers("/api/v1/auth/mfa/verify").hasAuthority(SessionState.MFA_PENDING.authority())
                        .requestMatchers("/api/v1/auth/mfa/enrol/**")
                        .hasAnyAuthority(FULL, SessionState.MFA_ENROLMENT_REQUIRED.authority())
                        .requestMatchers("/api/v1/auth/password/change")
                        .hasAnyAuthority(FULL, SessionState.PASSWORD_CHANGE_REQUIRED.authority())
                        .requestMatchers("/actuator/prometheus").access(metricsAccess(properties))
                        .requestMatchers("/api/v1/admin/**", "/actuator/**")
                        .access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.hasAuthority(FULL),
                                AuthorityAuthorizationManager.hasRole("ADMIN")))
                        .requestMatchers("/api/**").hasAuthority(FULL)
                        .anyRequest().permitAll());
        return http.build();
    }
}
