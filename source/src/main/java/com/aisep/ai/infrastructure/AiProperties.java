package com.aisep.ai.infrastructure;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code aisep.ai.*} (FR-AI-011, -012, -015). The API key comes only from the environment
 * ({@code AISEP_ANTHROPIC_API_KEY}); it is sent only to {@code base-url}.
 */
@ConfigurationProperties("aisep.ai")
public record AiProperties(
        @Nullable String anthropicApiKey,
        @DefaultValue("https://api.anthropic.com") String baseUrl,
        @DefaultValue("10m") Duration requestTimeout,
        @DefaultValue("4") int maxRetries,
        @DefaultValue("2s") Duration backoffBase,
        @DefaultValue("60s") Duration backoffMax,
        @DefaultValue("50") int requestsPerMinute,
        @DefaultValue("40000") int outputTokensPerMinute,
        @DefaultValue("30m") Duration reservationTtl,
        @DefaultValue("3") int charsPerTokenEstimate) {

    public boolean keyConfigured() {
        return anthropicApiKey != null && !anthropicApiKey.isBlank();
    }
}
