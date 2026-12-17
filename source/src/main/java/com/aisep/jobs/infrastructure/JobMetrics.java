package com.aisep.jobs.infrastructure;

import com.aisep.jobs.api.ConcurrencyClass;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Job metrics (NFR-OBS-02, SDD 16), per concurrency class: {@code aisep.jobs.queued} (waiting jobs,
 * counted every 15 s), {@code aisep.jobs.running} (on this node), {@code aisep.jobs.finished} by status,
 * {@code aisep.jobs.failed} by error code and {@code aisep.jobs.queue.wait} (first attempt, from
 * submission to start).
 */
@Component
class JobMetrics {

    private final MeterRegistry registry;
    private final JdbcClient jdbc;
    private final Map<ConcurrencyClass, AtomicLong> queued = new EnumMap<>(ConcurrencyClass.class);
    private final Map<ConcurrencyClass, Timer> waits = new EnumMap<>(ConcurrencyClass.class);

    JobMetrics(MeterRegistry registry, JdbcClient jdbc) {
        this.registry = registry;
        this.jdbc = jdbc;
        for (ConcurrencyClass cls : ConcurrencyClass.values()) {
            AtomicLong value = new AtomicLong();
            queued.put(cls, value);
            Gauge.builder("aisep.jobs.queued", value, AtomicLong::get).tag("class", tag(cls))
                    .description("Jobs waiting to run").register(registry);
            waits.put(cls, Timer.builder("aisep.jobs.queue.wait").tag("class", tag(cls))
                    .description("Time from submission to the start of the first attempt").register(registry));
        }
    }

    static String tag(ConcurrencyClass cls) {
        return cls.name().toLowerCase(Locale.ROOT);
    }

    /** Registers the running-jobs gauge of one class, read from the worker pool. */
    void running(ConcurrencyClass cls, IntSupplier value) {
        Gauge.builder("aisep.jobs.running", value::getAsInt).tag("class", tag(cls)).description("Jobs running on this node")
                .register(registry);
    }

    void started(ConcurrencyClass cls, int attempt, Instant created, Instant started) {
        if (attempt == 1) {
            waits.get(cls).record(Duration.between(created, started).isNegative() ? Duration.ZERO : Duration.between(created, started));
        }
    }

    void finished(ConcurrencyClass cls, String status, @Nullable String errorCode) {
        Counter.builder("aisep.jobs.finished").tag("class", tag(cls)).tag("status", status).register(registry).increment();
        if ("FAILED".equals(status) || "RETRY_SCHEDULED".equals(status)) {
            Counter.builder("aisep.jobs.failed").tag("class", tag(cls)).tag("code", errorCode == null ? "UNKNOWN" : errorCode)
                    .tag("retried", Boolean.toString("RETRY_SCHEDULED".equals(status))).register(registry).increment();
        }
    }

    @Scheduled(fixedDelayString = "PT15S", initialDelayString = "PT5S")
    void refreshQueued() {
        Map<ConcurrencyClass, Long> counts = new EnumMap<>(ConcurrencyClass.class);
        jdbc.sql("SELECT concurrency_class, count(*) AS n FROM jobs WHERE status = 'QUEUED' GROUP BY concurrency_class")
                .query((rs, i) -> counts.put(ConcurrencyClass.valueOf(rs.getString(1)), rs.getLong(2))).list();
        queued.forEach((cls, value) -> value.set(counts.getOrDefault(cls, 0L)));
    }
}
