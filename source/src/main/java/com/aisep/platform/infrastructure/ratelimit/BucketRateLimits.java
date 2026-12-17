package com.aisep.platform.infrastructure.ratelimit;

import com.aisep.platform.api.RateLimits;
import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * {@link RateLimits} with Bucket4j token buckets per category and user, refilled each minute. In
 * memory, which suits the single-node deployment of v1 (D-44). The per-minute limits are runtime
 * settings; a changed limit applies to the next request.
 */
@Component
class BucketRateLimits implements RateLimits, SettingsSection {

    static final String SECTION = "rate-limits";
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final int MAX_KEYS = 50_000;

    private record Entry(Bucket bucket, int limit, long createdMillis) {}

    private final Map<String, Entry> buckets = new ConcurrentHashMap<>();
    private final ObjectProvider<RuntimeSettings> settings;
    private final Clock clock;

    BucketRateLimits(ObjectProvider<RuntimeSettings> settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public void acquireForWebRequest(Category category, String subject) {
        if (RequestContextHolder.getRequestAttributes() != null) {
            acquire(category, subject);
        }
    }

    @Override
    public void acquire(Category category, String subject) {
        RuntimeSettings.Values v = settings.getObject().values(SECTION);
        int limit = switch (category) {
            case UPLOAD -> v.integer("uploadsPerMinute");
            case JOB_SUBMISSION -> v.integer("jobSubmissionsPerMinute");
        };
        long now = clock.millis();
        Entry entry = buckets.compute(category + ":" + subject, (k, current) -> current != null && current.limit() == limit
                ? current
                : new Entry(Bucket.builder().addLimit(b -> b.capacity(limit).refillIntervally(limit, WINDOW)).build(), limit, now));
        ConsumptionProbe probe = entry.bucket().tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfter = Math.max(1, (probe.getNanosToWaitForRefill() + 999_999_999L) / 1_000_000_000L);
            throw new Exceeded(category == Category.UPLOAD ? "uploads" : "job submissions", retryAfter);
        }
        if (buckets.size() > MAX_KEYS) {
            buckets.entrySet().removeIf(e -> now - e.getValue().createdMillis() >= WINDOW.toMillis());
        }
    }

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "Rate limits";
    }

    @Override
    public String description() {
        return "Per-user limits for uploads and for starting jobs from the web (builds, test runs, scans, agent sessions, "
                + "documents, releases). Sign-in and password-reset limits are in aisep.security.";
    }

    @Override
    public int order() {
        return 25;
    }

    @Override
    public List<SettingField> fields() {
        return List.of(
                SettingField.integer("uploadsPerMinute", "Uploads per user", 30, 1, 10_000, "per minute",
                        "Document, template and repository-archive uploads."),
                SettingField.integer("jobSubmissionsPerMinute", "Job starts per user", 60, 1, 10_000, "per minute",
                        "Requests that start a job. Repeating a request with the same idempotency key does not count."));
    }
}
