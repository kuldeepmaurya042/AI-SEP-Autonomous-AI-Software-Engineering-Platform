package com.aisep.jobs.infrastructure;

import com.aisep.jobs.api.JobEvent;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.spi.ClaimGate;
import com.aisep.jobs.spi.JobAuthorizer;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.jobs.spi.RetryableJobException;
import com.aisep.shared.Correlation;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs queued jobs. One poller per concurrency class claims work up to the class limit and runs
 * each job on its own virtual thread. A heartbeat extends leases; a reaper reclaims jobs whose
 * worker died (SDD 7.1).
 */
@Component
class JobWorkerPool implements SmartLifecycle, org.springframework.beans.factory.DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(JobWorkerPool.class);

    private final JdbcJobStore store;
    private final JobsProperties properties;
    private final ConcurrencyLimits limits;
    private final Map<String, JobHandler> handlers;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final String owner;
    private final ObjectProvider<JobAuthorizer> authorizer;
    private final ObjectProvider<ClaimGate> gates;
    private final JobMetrics metrics;

    /** Jobs of each class running on this node; the limit is read from the runtime settings at every poll. */
    private final Map<ConcurrencyClass, AtomicInteger> inUse = new EnumMap<>(ConcurrencyClass.class);
    private final Map<ConcurrencyClass, Wakeup> wakeups = new EnumMap<>(ConcurrencyClass.class);
    private final Map<UUID, DefaultJobContext> running = new ConcurrentHashMap<>();
    private volatile boolean active;
    private ScheduledExecutorService maintenance;

    JobWorkerPool(
            JdbcJobStore store,
            JobsProperties properties,
            ConcurrencyLimits limits,
            List<JobHandler> handlerList,
            AuditRecorder audit,
            ApplicationEventPublisher events,
            JsonMapper json,
            TransactionTemplate tx,
            ObjectProvider<JobAuthorizer> authorizer,
            ObjectProvider<ClaimGate> gates,
            JobMetrics metrics) {
        this.store = store;
        this.authorizer = authorizer;
        this.gates = gates;
        this.metrics = metrics;
        this.properties = properties;
        this.limits = limits;
        this.handlers =
                handlerList.stream()
                        .collect(Collectors.toMap(JobHandler::type, Function.identity()));
        this.audit = audit;
        this.events = events;
        this.json = json;
        this.tx = tx;
        this.owner =
                ManagementFactory.getRuntimeMXBean().getName()
                        + ":"
                        + UUID.randomUUID().toString().substring(0, 8);
        for (ConcurrencyClass cls : ConcurrencyClass.values()) {
            AtomicInteger busy = new AtomicInteger();
            inUse.put(cls, busy);
            metrics.running(cls, busy::get);
            wakeups.put(cls, new Wakeup());
        }
    }

    @Override
    public void start() {
        if (!properties.workersEnabled() || active) {
            return;
        }
        active = true;
        maintenance =
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().name("aisep-jobs-maintenance").daemon().factory());
        long heartbeat = properties.heartbeatInterval().toMillis();
        maintenance.scheduleWithFixedDelay(this::heartbeat, heartbeat, heartbeat, TimeUnit.MILLISECONDS);
        long reaper = properties.reaperInterval().toMillis();
        maintenance.scheduleWithFixedDelay(this::reapSafely, reaper, reaper, TimeUnit.MILLISECONDS);
        for (ConcurrencyClass cls : ConcurrencyClass.values()) {
            Thread.ofVirtual().name("aisep-jobs-" + cls.name().toLowerCase()).start(() -> pollLoop(cls));
        }
        log.info("Job workers started as {}", owner);
    }

    @Override
    public void stop() {
        active = false;
        wakeups.values().forEach(Wakeup::signal);
        if (maintenance != null) {
            maintenance.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return active;
    }

    /** Also stops the pollers when startup fails after they began (the lifecycle stop is not called then). */
    @Override
    public void destroy() {
        stop();
    }

    /** Wakes the poller of a class, for example after a NOTIFY. */
    void signal(ConcurrencyClass cls) {
        Wakeup wakeup = wakeups.get(cls);
        if (wakeup != null) {
            wakeup.signal();
        }
    }

    /** Flags a running job on this node for cancellation. */
    void cancelRunning(UUID jobId) {
        DefaultJobContext context = running.get(jobId);
        if (context != null) {
            context.markCancelRequested();
        }
    }

    /**
     * Re-checks authorization of this user's running jobs now (BR-05). Denied jobs are flagged and
     * end {@code CANCELLED_PERMISSION} at their next check; queued and paused jobs are checked when
     * they next start.
     */
    int recheck(UUID requestedBy) {
        int revoked = 0;
        for (DefaultJobContext context : running.values()) {
            if (requestedBy.equals(context.requestedBy()) && !context.checkAccess()) {
                revoked++;
            }
        }
        return revoked;
    }

    int runningCount() {
        return running.size();
    }

    private void pollLoop(ConcurrencyClass cls) {
        AtomicInteger busy = inUse.get(cls);
        while (active) {
            try {
                int free = limits.limit(cls) - busy.get();
                boolean gated = gates.stream().anyMatch(g -> !g.mayClaim(cls));
                if (free > 0 && !gated) {
                    List<JdbcJobStore.JobRow> claimed =
                            store.claim(cls, free, owner, properties.leaseDuration().toSeconds());
                    for (JdbcJobStore.JobRow row : claimed) {
                        busy.incrementAndGet();
                        Thread.ofVirtual()
                                .name("aisep-job-" + row.id())
                                .start(
                                        () -> {
                                            try {
                                                execute(row);
                                            } finally {
                                                busy.decrementAndGet();
                                                signal(cls);
                                            }
                                        });
                    }
                    if (claimed.size() == free) {
                        continue;
                    }
                }
                wakeups.get(cls).await(properties.pollInterval().toMillis());
            } catch (RuntimeException e) {
                log.warn("Job poller for {} failed; retrying", cls, e);
                wakeups.get(cls).await(properties.pollInterval().toMillis());
            }
        }
    }

    private void execute(JdbcJobStore.JobRow row) {
        Instant started = Instant.now();
        metrics.started(row.concurrencyClass(), row.attempt(), row.createdAt(), started);
        JobHandler handler = handlers.get(row.type());
        DefaultJobContext context = new DefaultJobContext(row, store, events, json,
                handler == null ? null : handler.operation(), authorizer.getIfAvailable());
        running.put(row.id(), context);
        MDC.put(Correlation.MDC_KEY, row.correlationId());
        MDC.put("jobId", row.id().toString());
        if (row.projectId() != null) {
            MDC.put("projectId", row.projectId().toString());
        }
        if (row.requestedBy() != null) {
            MDC.put("userId", row.requestedBy().toString());
        }
        JobOutcome outcome;
        try {
            if (handler == null) {
                outcome = JobOutcome.failed("NO_HANDLER", "No handler is registered for " + row.type());
            } else if (context.cancelRequested()) {
                outcome = JobOutcome.cancelled("Cancelled before start");
            } else if (!context.checkAccess()) {
                outcome = JobOutcome.cancelledForPermission("The requester is no longer authorized");
            } else {
                context.progress("job.started", Map.of("jobType", row.type(), "attempt", row.attempt()));
                outcome = handler.handle(context);
            }
            if (context.permissionRevoked() && !(outcome instanceof JobOutcome.Cancelled c
                    && c.status() == JobStatus.CANCELLED_PERMISSION)) {
                // Whatever the handler returned, work done after the revocation is not accepted.
                outcome = JobOutcome.cancelledForPermission("The requester is no longer authorized");
            }
        } catch (RetryableJobException e) {
            outcome = JobOutcome.retryLater(e.code(), e.getMessage());
        } catch (com.aisep.shared.AisepException e) {
            // An expected application error: its code and message are safe to show (ERR-01, ERR-13).
            log.warn("Job {} of type {} failed: {}", row.id(), row.type(), e.code());
            outcome = JobOutcome.failed(e.code(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("Job {} of type {} failed", row.id(), row.type(), e);
            outcome = JobOutcome.failed("HANDLER_ERROR", "The job failed unexpectedly.");
        } finally {
            running.remove(row.id());
        }
        try {
            if (context.leaseLost()) {
                log.warn("Lease of job {} was lost; its result is discarded", row.id());
            } else {
                JobOutcome finalOutcome = outcome;
                tx.executeWithoutResult(status -> finish(row, finalOutcome, started));
            }
        } finally {
            MDC.clear();
        }
    }

    private void finish(JdbcJobStore.JobRow row, JobOutcome outcome, Instant started) {
        String recorded;
        String error = null;
        boolean updated;
        switch (outcome) {
            case JobOutcome.Succeeded s -> {
                updated = store.finishSucceeded(row.id(), owner, s.resultJson());
                recorded = JobStatus.SUCCEEDED.name();
            }
            case JobOutcome.Failed f -> {
                error = f.code() + ": " + f.message();
                if (f.retryable() && row.attempt() < row.maxAttempts()) {
                    updated =
                            store.requeueForRetry(
                                    row.id(), owner, f.code(), f.message(), backoffMillis(row.attempt()));
                    recorded = "RETRY_SCHEDULED";
                } else {
                    updated = store.finishFailed(row.id(), owner, f.code(), f.message());
                    recorded = JobStatus.FAILED.name();
                }
            }
            case JobOutcome.Paused p -> {
                updated = store.finishWithStatus(row.id(), owner, p.status(), p.reason());
                recorded = p.status().name();
            }
            case JobOutcome.Cancelled c -> {
                updated = store.finishWithStatus(row.id(), owner, c.status(), c.reason());
                recorded = c.status().name();
            }
        }
        if (!updated) {
            log.warn("Job {} changed state elsewhere; outcome {} not applied", row.id(), recorded);
            return;
        }
        store.recordAttempt(row.id(), row.attempt(), owner, started, recorded, error);
        String code = outcome instanceof JobOutcome.Failed f ? f.code() : null;
        afterCommit(() -> metrics.finished(row.concurrencyClass(), recorded, code));
        JobEvent finished = store.insertEvent(row.id(), row.projectId(), row.requestedBy(), "job.finished",
                json.writeValueAsString(Map.of("jobType", row.type(), "status", recorded)));
        afterCommit(() -> events.publishEvent(finished));
        if (row.parentJobId() != null && !(outcome instanceof JobOutcome.Paused) && !"RETRY_SCHEDULED".equals(recorded)) {
            store.resumeParentsWithFinishedChildren();
        }
        if (!"RETRY_SCHEDULED".equals(recorded)) {
            audit.record(
                    AuditEvent.bySystem(
                            "JOB_FINISHED",
                            row.projectId(),
                            Map.of(
                                    "jobId", row.id().toString(),
                                    "jobType", row.type(),
                                    "status", recorded,
                                    "attempt", row.attempt()),
                            JobStatus.SUCCEEDED.name().equals(recorded)
                                    ? AuditEvent.Outcome.SUCCESS
                                    : AuditEvent.Outcome.FAILURE));
        }
    }

    private static void afterCommit(Runnable action) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    long backoffMillis(int attempt) {
        long base = properties.retryBaseDelay().toMillis();
        long max = properties.retryMaxDelay().toMillis();
        long exponential = base * (1L << Math.min(Math.max(attempt - 1, 0), 20));
        long capped = Math.min(exponential, max);
        long jitter = (long) (capped * 0.2 * ThreadLocalRandom.current().nextDouble());
        return capped + jitter;
    }

    private void heartbeat() {
        long lease = properties.leaseDuration().toSeconds();
        for (DefaultJobContext context : running.values()) {
            try {
                Optional<Boolean> renewed = store.renewLease(context.jobId(), owner, lease);
                if (renewed.isEmpty()) {
                    context.markLeaseLost();
                } else if (renewed.get()) {
                    context.markCancelRequested();
                }
            } catch (RuntimeException e) {
                log.warn("Lease renewal for job {} failed", context.jobId(), e);
            }
        }
    }

    /** Reclaims jobs whose lease expired; visible for tests. */
    List<UUID> reapExpiredLeases() {
        List<UUID> reaped = new java.util.ArrayList<>(store.reapExpiredLeases());
        reaped.addAll(store.resumeParentsWithFinishedChildren());
        if (!reaped.isEmpty()) {
            log.warn("Reclaimed {} job(s) with expired leases", reaped.size());
            wakeups.values().forEach(Wakeup::signal);
        }
        return reaped;
    }

    private void reapSafely() {
        try {
            reapExpiredLeases();
        } catch (RuntimeException e) {
            log.warn("Lease reaper failed", e);
        }
    }

    /** A one-slot signal that lets a poller sleep until work may be available. */
    static final class Wakeup {
        private boolean signalled;

        synchronized void signal() {
            signalled = true;
            notifyAll();
        }

        synchronized void await(long millis) {
            if (!signalled) {
                try {
                    wait(millis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            signalled = false;
        }
    }
}
