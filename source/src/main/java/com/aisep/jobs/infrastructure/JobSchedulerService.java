package com.aisep.jobs.infrastructure;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.JobEvent;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.platform.api.RateLimits;
import com.aisep.shared.Correlation;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Application service behind {@link JobScheduler}. */
@Service
class JobSchedulerService implements JobScheduler {

    private final JdbcJobStore queue;
    private final AuditRecorder audit;

    private final ObjectProvider<JobWorkerPool> workers;
    private final RateLimits rateLimits;

    private final ObjectProvider<com.aisep.jobs.spi.JobHandler> handlers;

    JobSchedulerService(JdbcJobStore queue, AuditRecorder audit, ObjectProvider<JobWorkerPool> workers, RateLimits rateLimits,
            ObjectProvider<com.aisep.jobs.spi.JobHandler> handlers) {
        this.handlers = handlers;
        this.queue = queue;
        this.audit = audit;
        this.workers = workers;
        this.rateLimits = rateLimits;
    }

    @Override
    @Transactional(readOnly = true)
    public Statistics statistics(java.time.Instant since) {
        return queue.statistics(since);
    }

    @Override
    @Transactional(readOnly = true)
    public List<JobView> recentForUser(UUID userId, int limit) {
        return queue.recentForUser(userId, Math.max(1, Math.min(limit, 200))).stream()
                .map(JdbcJobStore.JobRow::toView).toList();
    }

    @Override
    public int recheckAuthorization(UUID userId) {
        JobWorkerPool pool = workers.getIfAvailable();
        return pool == null ? 0 : pool.recheck(userId);
    }

    @Override
    @Transactional
    public JobView submit(JobRequest request) {
        UUID id = Ids.newId();
        boolean inserted = queue.insert(id, request, Correlation.currentOrNew());
        if (!inserted) {
            String key = request.idempotencyKey();
            if (key == null) {
                throw new IllegalStateException("Job insert ignored without an idempotency key");
            }
            return queue.findByIdempotencyKey(request.requestedBy(), key)
                    .map(JdbcJobStore.JobRow::toView)
                    .orElseThrow(() -> new IllegalStateException("Idempotent job not found"));
        }
        if (request.requestedBy() != null && request.parentJobId() == null) {
            // A user's request from the web; repeats with the same idempotency key returned above (SEC-15).
            // The limit is checked after the insert so a refused submission rolls back with this transaction.
            rateLimits.acquireForWebRequest(RateLimits.Category.JOB_SUBMISSION, request.requestedBy().toString());
        }
        Map<String, Object> target = new HashMap<>();
        target.put("jobId", id.toString());
        target.put("jobType", request.type());
        audit.record(
                new AuditEvent(
                        request.requestedBy(),
                        request.requestedBy() == null
                                ? AuditEvent.ActorType.SYSTEM
                                : AuditEvent.ActorType.USER,
                        "JOB_SUBMITTED",
                        request.projectId(),
                        target,
                        AuditEvent.Outcome.SUCCESS));
        return queue.find(id).orElseThrow().toView();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<JobView> find(UUID jobId) {
        return queue.find(jobId).map(JdbcJobStore.JobRow::toView);
    }

    @Override
    @Transactional
    public void requestCancel(UUID jobId, String reason) {
        JobView job =
                queue.find(jobId).map(JdbcJobStore.JobRow::toView).orElseThrow(() -> new Errors.NotFound("Job"));
        if (job.status().isTerminal()) {
            return;
        }
        boolean suspended = queue.cancelIfNotRunning(jobId, reason);
        boolean changed = suspended || queue.flagRunningForCancel(jobId, reason);
        if (suspended) {
            // A suspended parent has no runner to stop its children (FR-AI-013).
            for (UUID child : queue.unfinishedChildren(jobId)) {
                requestCancel(child, reason);
            }
        }
        if (changed) {
            audit.record(
                    AuditEvent.bySystem(
                            "JOB_CANCEL_REQUESTED",
                            job.projectId(),
                            Map.of("jobId", jobId.toString(), "reason", reason),
                            AuditEvent.Outcome.SUCCESS));
        }
    }

    @Override
    @Transactional
    public void resume(UUID jobId) {
        JobView job =
                queue.find(jobId).map(JdbcJobStore.JobRow::toView).orElseThrow(() -> new Errors.NotFound("Job"));
        if (!job.status().isPaused()) {
            throw new Errors.Conflict("JOB_NOT_PAUSED", "Only a paused job can be resumed.");
        }
        queue.resume(jobId);
    }

    @Override
    @Transactional
    public JobView retry(UUID jobId, String idempotencyKey) {
        JobView job =
                queue.find(jobId).map(JdbcJobStore.JobRow::toView).orElseThrow(() -> new Errors.NotFound("Job"));
        if (job.status() != JobStatus.FAILED
                && job.status() != JobStatus.CANCELLED
                && job.status() != JobStatus.CANCELLED_PERMISSION) {
            throw new Errors.Conflict(
                    "JOB_NOT_RETRYABLE", "Only a failed or cancelled job can be retried.");
        }
        String failedPayload = queue.find(jobId).orElseThrow().payloadJson();
        String payload = handlers.orderedStream().filter(h -> h.type().equals(job.type())).findFirst()
                .map(h -> h.retryPayload(failedPayload)).orElse(failedPayload);
        JobRequest request =
                new JobRequest(
                        job.type(),
                        job.concurrencyClass(),
                        payload,
                        job.projectId(),
                        job.requestedBy(),
                        idempotencyKey,
                        jobId,
                        JobRequest.DEFAULT_PRIORITY,
                        null,
                        job.maxAttempts());
        return submit(request);
    }

    @Override
    @Transactional(readOnly = true)
    public List<JobEvent> eventsForUser(UUID userId, long afterEventId, int limit) {
        return queue.eventsFor(userId, null, afterEventId, limit);
    }

    @Override
    public List<JobEvent> eventsForProject(UUID projectId, long afterEventId, int limit) {
        return queue.eventsFor(null, projectId, afterEventId, limit);
    }

    @Override
    public List<JobEvent> events(UUID jobId, long afterEventId) {
        return queue.events(jobId, afterEventId);
    }
}
