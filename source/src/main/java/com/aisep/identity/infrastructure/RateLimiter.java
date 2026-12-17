package com.aisep.identity.infrastructure;

import com.aisep.shared.AisepException;
import java.time.Clock;
import java.time.Duration;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Request limits for sensitive endpoints, per client address and per account (FR-AUTH-009,
 * SEC-15), using Bucket4j token buckets with interval refill (SDD 5.2). In-memory, which suits
 * the single-node deployment of v1.
 */
@Component
public class RateLimiter {

    private static final int MAX_KEYS = 50_000;

    private record Entry(Bucket bucket, int limit, Duration window, long createdMillis) {}

    private final Map<String, Entry> buckets = new ConcurrentHashMap<>();
    private final Clock clock;

    RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Counts one request for the key; throws {@link RateLimited} once the limit is exceeded. */
    public void acquire(String key, int limit, Duration window) {
        long now = clock.millis();
        Entry entry = buckets.compute(key, (k, current) -> current != null
                        && current.limit() == limit && current.window().equals(window)
                ? current
                : new Entry(Bucket.builder().addLimit(b -> b.capacity(limit).refillIntervally(limit, window)).build(),
                        limit, window, now));
        ConsumptionProbe probe = entry.bucket().tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfter = Math.max(1, (probe.getNanosToWaitForRefill() + 999_999_999L) / 1_000_000_000L);
            throw new RateLimited(retryAfter);
        }
        if (buckets.size() > MAX_KEYS) {
            // Entries older than their window have refilled completely; dropping them loses nothing.
            buckets.entrySet().removeIf(e -> now - e.getValue().createdMillis() >= e.getValue().window().toMillis());
        }
    }

    /** Too many requests; the response carries {@code Retry-After}. */
    public static final class RateLimited extends AisepException {
        private static final long serialVersionUID = 1L;
        private final long retryAfterSeconds;

        RateLimited(long retryAfterSeconds) {
            super("RATE_LIMITED", HttpStatus.TOO_MANY_REQUESTS, "Too many attempts. Try again later.");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        @Override
        public Map<String, String> responseHeaders() {
            return Map.of("Retry-After", Long.toString(retryAfterSeconds));
        }
    }
}
