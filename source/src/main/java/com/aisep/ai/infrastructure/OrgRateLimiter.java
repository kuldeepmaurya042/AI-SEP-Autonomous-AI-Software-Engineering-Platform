package com.aisep.ai.infrastructure;

import com.aisep.ai.api.AiProviderException;
import io.github.bucket4j.Bucket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Component;

/**
 * Organisation-wide limiter in front of the provider (FR-AI-012): requests per minute and output
 * tokens per minute from {@code aisep.ai.*}, plus pauses the provider asks for through its
 * rate-limit headers and {@code retry-after}. AI-SEP runs as one process, so in-memory buckets
 * cover the whole organisation.
 */
@Component
public class OrgRateLimiter {

    private final Bucket requests;
    private final Bucket outputTokens;
    private final AtomicReference<Instant> pausedUntil = new AtomicReference<>(Instant.EPOCH);
    private final Clock clock;

    public OrgRateLimiter(AiProperties properties, Clock clock) {
        int rpm = Math.max(1, properties.requestsPerMinute());
        int otpm = Math.max(1, properties.outputTokensPerMinute());
        this.requests = Bucket.builder().addLimit(b -> b.capacity(rpm).refillGreedy(rpm, Duration.ofMinutes(1))).build();
        this.outputTokens = Bucket.builder().addLimit(b -> b.capacity(otpm).refillGreedy(otpm, Duration.ofMinutes(1))).build();
        this.clock = clock;
    }

    /** Waits for a request slot; returns false if cancelled while waiting. */
    public boolean acquire(BooleanSupplier cancelled) {
        while (true) {
            if (cancelled.getAsBoolean()) {
                return false;
            }
            Duration pause = Duration.between(clock.instant(), pausedUntil.get());
            if (pause.isPositive()) {
                sleep(pause);
                continue;
            }
            if (outputTokens.getAvailableTokens() <= 0) {
                sleep(Duration.ofMillis(500));
                continue;
            }
            var probe = requests.tryConsumeAndReturnRemaining(1);
            if (probe.isConsumed()) {
                return true;
            }
            sleep(Duration.ofNanos(probe.getNanosToWaitForRefill()));
        }
    }

    /** Charges the output tokens a finished call used; later callers wait while the bucket is negative. */
    public void recordOutput(long tokens) {
        if (tokens > 0) {
            outputTokens.consumeIgnoringRateLimits(tokens);
        }
    }

    /** Honours the provider's rate-limit headers (names as documented for the Anthropic API). */
    public void observe(Map<String, List<String>> headers) {
        String remaining = first(headers, "anthropic-ratelimit-requests-remaining");
        String reset = first(headers, "anthropic-ratelimit-requests-reset");
        if ("0".equals(remaining) && reset != null) {
            try {
                pauseUntil(OffsetDateTime.parse(reset).toInstant());
            } catch (DateTimeParseException ignored) {
                // an unexpected format is ignored; the next 429 carries retry-after
            }
        }
    }

    public void pauseFor(Duration duration) {
        pauseUntil(clock.instant().plus(duration));
    }

    private void pauseUntil(Instant until) {
        pausedUntil.accumulateAndGet(until, (a, b) -> a.isAfter(b) ? a : b);
    }

    private static @org.jspecify.annotations.Nullable String first(Map<String, List<String>> headers, String name) {
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
                return e.getValue().getFirst();
            }
        }
        return null;
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(Math.max(1, Math.min(d.toMillis(), 1000)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiProviderException("INTERRUPTED", "Interrupted while waiting for the rate limiter", false, null, 0,
                    null, e);
        }
    }
}
