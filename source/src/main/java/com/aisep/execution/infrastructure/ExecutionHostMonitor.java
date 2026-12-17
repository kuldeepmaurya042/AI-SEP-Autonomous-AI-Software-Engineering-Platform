package com.aisep.execution.infrastructure;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.spi.ClaimGate;
import com.aisep.platform.spi.ConnectionCheck;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Watches the execution host (ERR-09, NFR-REL-05, SDD 16). Every {@code aisep.execution.monitor-interval}
 * it pings the engine over mutual TLS. While the host is unreachable:
 * <ul>
 *   <li>health reports {@code DEGRADED} (HTTP 200) rather than down, so the UI stays usable; readiness
 *       is unaffected;</li>
 *   <li>builds, tests, scans, parsing and rendering are not claimed, so they wait in the queue instead of
 *       failing; runs already started end with the infrastructure cause {@code EXECUTION_HOST};</li>
 *   <li>a change of state is audited, which notifies the administrators.</li>
 * </ul>
 */
@Component("executionHost")
class ExecutionHostMonitor implements ClaimGate, HealthIndicator, SmartLifecycle {

    static final Status DEGRADED = new Status("DEGRADED", "The execution host is unreachable");
    static final Set<ConcurrencyClass> NEEDS_HOST =
            EnumSet.of(ConcurrencyClass.BUILD, ConcurrencyClass.TEST, ConcurrencyClass.SCAN, ConcurrencyClass.PARSE, ConcurrencyClass.RENDER);
    private static final Logger log = LoggerFactory.getLogger(ExecutionHostMonitor.class);

    private record State(boolean available, Instant since, String detail) {}

    private final DockerExecutionEnvironment environment;
    private final ExecutionProperties properties;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TransactionTemplate tx;
    private volatile @Nullable State state;
    private volatile @Nullable ScheduledExecutorService timer;

    ExecutionHostMonitor(DockerExecutionEnvironment environment, ExecutionProperties properties, AuditRecorder audit, Clock clock,
            TransactionTemplate tx) {
        this.tx = tx;
        this.environment = environment;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    /** Checks the host now and records a change of state; returns whether it is reachable. */
    boolean checkNow() {
        ConnectionCheck.Result result = environment.check();
        boolean up = result.status() == ConnectionCheck.Status.OK;
        State previous = state;
        if (previous == null || previous.available() != up) {
            state = new State(up, clock.instant(), result.detail());
            if (previous != null || !up) {
                // The first check records only an outage, so a normal start is not reported as a recovery.
                // In a transaction, so the notifications are written with the audit record (D-190).
                tx.executeWithoutResult(status -> audit.record(AuditEvent.bySystem(
                        up ? "EXECUTION_HOST_AVAILABLE" : "EXECUTION_HOST_UNAVAILABLE", null,
                        Map.of("host", properties.dockerHost(), "reason", result.detail()),
                        up ? AuditEvent.Outcome.SUCCESS : AuditEvent.Outcome.FAILURE)));
                if (up) {
                    log.info("Execution host {} is reachable again", properties.dockerHost());
                } else {
                    log.warn("Execution host {} is unreachable: {}", properties.dockerHost(), result.detail());
                }
            }
        }
        return up;
    }

    @Override
    public boolean mayClaim(ConcurrencyClass cls) {
        State s = state;
        return !properties.holdJobsWhileUnavailable() || !NEEDS_HOST.contains(cls) || s == null || s.available();
    }

    @Override
    public Health health() {
        State s = state;
        if (s == null) {
            return Health.unknown().build();
        }
        return s.available() ? Health.up().build() : Health.status(DEGRADED).build();
    }

    @Override
    public void start() {
        ScheduledExecutorService t = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("aisep-execution-monitor").daemon().factory());
        long interval = Math.max(1000, properties.monitorInterval().toMillis());
        t.scheduleWithFixedDelay(() -> {
            try {
                checkNow();
            } catch (RuntimeException e) {
                log.warn("Execution host check failed", e);
            }
        }, 0, interval, TimeUnit.MILLISECONDS);
        timer = t;
    }

    @Override
    public void stop() {
        ScheduledExecutorService t = timer;
        if (t != null) {
            t.shutdownNow();
        }
        timer = null;
    }

    @Override
    public boolean isRunning() {
        return timer != null;
    }
}
