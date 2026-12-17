package com.aisep.identity.infrastructure;

import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code aisep.security.*}: authentication, session and cross-origin settings (FR-AUTH-004..009, SEC-11). */
@ConfigurationProperties("aisep.security")
public record SecurityProperties(
        @DefaultValue("30m") Duration sessionIdle,
        @DefaultValue("12h") Duration sessionAbsolute,
        @DefaultValue("true") boolean secureCookies,
        @DefaultValue("5") int maxFailedLogins,
        @DefaultValue("15m") Duration lockDuration,
        @DefaultValue("12") int passwordMinLength,
        @DefaultValue("20") int loginLimitPerIp,
        @DefaultValue("10") int loginLimitPerAccount,
        @DefaultValue("1m") Duration rateLimitWindow,
        @DefaultValue("30m") Duration resetTokenTtl,
        @DefaultValue("60m") Duration bootstrapTokenTtl,
        @DefaultValue("72h") Duration invitationTokenTtl,
        @DefaultValue("AI-SEP") String mfaIssuer,
        @DefaultValue("http://localhost:8080") String publicBaseUrl,
        @DefaultValue("ai-sep@localhost") String mailFrom,
        @DefaultValue({}) List<String> allowedOrigins,
        @DefaultValue("") String metricsToken) {

    private static final Pattern ORIGIN = Pattern.compile("^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?$");

    /**
     * {@code allowed-origins}: other web origins that may call the API with the user's session (SEC-11).
     * Empty (the default) means same-origin only. Each entry is an exact origin; wildcards are refused
     * because the API uses credentials.
     */
    public SecurityProperties {
        allowedOrigins = List.copyOf(allowedOrigins);
        if (!metricsToken.isEmpty() && metricsToken.length() < 32) {
            throw new IllegalArgumentException("AISEP_METRICS_TOKEN must be at least 32 characters");
        }
        for (String origin : allowedOrigins) {
            if (!ORIGIN.matcher(origin).matches()) {
                throw new IllegalArgumentException("aisep.security.allowed-origins: '" + origin
                        + "' is not an origin like https://host[:port] (no path, no wildcard)");
            }
        }
    }
}
