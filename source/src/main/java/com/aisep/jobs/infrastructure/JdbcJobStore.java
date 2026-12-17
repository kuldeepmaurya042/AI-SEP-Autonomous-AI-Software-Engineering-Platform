package com.aisep.jobs.infrastructure;

import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobEvent;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.jobs.spi.StepState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** SQL for the job queue. All time comparisons use the database clock. */
@Repository
class JdbcJobStore {

    private static final String RUNNING_BY_OWNER =
            " WHERE id = :id AND lease_owner = :owner AND status = 'RUNNING'";

    private final JdbcClient jdbc;

    JdbcJobStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts the job unless the idempotency key already exists. Returns true if inserted. */
    boolean insert(UUID id, JobRequest r, String correlationId) {
        int rows =
                jdbc.sql(
                                """
                                INSERT INTO jobs (id, type, concurrency_class, project_id, requested_by,
                                    parent_job_id, idempotency_key, status, priority, run_after,
                                    max_attempts, payload, correlation_id, created_at, updated_at)
                                VALUES (:id, :type, :cls, :project, :requestedBy, :parent, :key,
                                    'QUEUED', :priority, COALESCE(:runAfter, now()), :maxAttempts,
                                    CAST(:payload AS jsonb), :correlationId, now(), now())
                                ON CONFLICT DO NOTHING
                                """)
                        .param("id", id)
                        .param("type", r.type())
                        .param("cls", r.concurrencyClass().name())
                        .param("project", r.projectId())
                        .param("requestedBy", r.requestedBy())
                        .param("parent", r.parentJobId())
                        .param("key", r.idempotencyKey())
                        .param("priority", r.priority())
                        .param("runAfter", r.runAfter() == null ? null : Timestamp.from(r.runAfter()))
                        .param("maxAttempts", r.maxAttempts())
                        .param("payload", r.payloadJson())
                        .param("correlationId", correlationId)
                        .update();
        return rows == 1;
    }

    Optional<JobRow> findByIdempotencyKey(@Nullable UUID requestedBy, String key) {
        return jdbc.sql(
                        "SELECT * FROM jobs WHERE requested_by IS NOT DISTINCT FROM :requestedBy"
                                + " AND idempotency_key = :key")
                .param("requestedBy", requestedBy)
                .param("key", key)
                .query((rs, n) -> JobRow.from(rs))
                .optional();
    }

    Optional<JobRow> find(UUID id) {
        return jdbc.sql("SELECT * FROM jobs WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> JobRow.from(rs))
                .optional();
    }

    List<JobRow> recentForUser(UUID userId, int limit) {
        return jdbc.sql("SELECT * FROM jobs WHERE requested_by = :u ORDER BY created_at DESC LIMIT :limit")
                .param("u", userId)
                .param("limit", limit)
                .query((rs, n) -> JobRow.from(rs))
                .list();
    }

    /** Claims up to {@code limit} runnable jobs of a class for this worker. */
    @Transactional
    List<JobRow> claim(ConcurrencyClass cls, int limit, String owner, long leaseSeconds) {
        return jdbc.sql(
                        """
                        UPDATE jobs SET status = 'RUNNING', lease_owner = :owner,
                               lease_until = now() + make_interval(secs => :lease),
                               attempt = attempt + 1, started_at = COALESCE(started_at, now()),
                               updated_at = now()
                         WHERE id IN (SELECT id FROM jobs
                                       WHERE concurrency_class = :cls AND status = 'QUEUED'
                                         AND run_after <= now() AND NOT cancel_requested
                                       ORDER BY priority, created_at
                                       FOR UPDATE SKIP LOCKED
                                       LIMIT :limit)
                        RETURNING *
                        """)
                .param("owner", owner)
                .param("lease", leaseSeconds)
                .param("cls", cls.name())
                .param("limit", limit)
                .query((rs, n) -> JobRow.from(rs))
                .list();
    }

    /** Extends the lease. Empty if the lease was lost; otherwise whether cancel was requested. */
    Optional<Boolean> renewLease(UUID id, String owner, long leaseSeconds) {
        return jdbc.sql(
                        "UPDATE jobs SET lease_until = now() + make_interval(secs => :lease),"
                                + " updated_at = now()"
                                + RUNNING_BY_OWNER
                                + " RETURNING cancel_requested")
                .param("lease", leaseSeconds)
                .param("id", id)
                .param("owner", owner)
                .query(Boolean.class)
                .optional();
    }

    boolean finishSucceeded(UUID id, String owner, String resultJson) {
        return jdbc.sql(
                                "UPDATE jobs SET status = 'SUCCEEDED', result = CAST(:result AS jsonb),"
                                        + " lease_owner = NULL, lease_until = NULL, finished_at = now(),"
                                        + " updated_at = now()"
                                        + RUNNING_BY_OWNER)
                        .param("result", resultJson)
                        .param("id", id)
                        .param("owner", owner)
                        .update()
                == 1;
    }

    boolean finishFailed(UUID id, String owner, String code, String message) {
        return jdbc.sql(
                                "UPDATE jobs SET status = 'FAILED', error_code = :code,"
                                        + " error_message = :message, lease_owner = NULL,"
                                        + " lease_until = NULL, finished_at = now(), updated_at = now()"
                                        + RUNNING_BY_OWNER)
                        .param("code", code)
                        .param("message", truncate(message))
                        .param("id", id)
                        .param("owner", owner)
                        .update()
                == 1;
    }

    boolean requeueForRetry(UUID id, String owner, String code, String message, long delayMillis) {
        return jdbc.sql(
                                "UPDATE jobs SET status = 'QUEUED', error_code = :code,"
                                        + " error_message = :message, lease_owner = NULL,"
                                        + " lease_until = NULL,"
                                        + " run_after = now() + make_interval(secs => :delay),"
                                        + " updated_at = now()"
                                        + RUNNING_BY_OWNER)
                        .param("code", code)
                        .param("message", truncate(message))
                        .param("delay", delayMillis / 1000.0)
                        .param("id", id)
                        .param("owner", owner)
                        .update()
                == 1;
    }

    boolean finishWithStatus(UUID id, String owner, JobStatus status, String reason) {
        String finished = status.isTerminal() ? ", finished_at = now()" : "";
        return jdbc.sql(
                                "UPDATE jobs SET status = :status, status_reason = :reason,"
                                        + " lease_owner = NULL, lease_until = NULL, updated_at = now()"
                                        + finished
                                        + RUNNING_BY_OWNER)
                        .param("status", status.name())
                        .param("reason", truncate(reason))
                        .param("id", id)
                        .param("owner", owner)
                        .update()
                == 1;
    }

    /** Returns expired running jobs to the queue, or fails them when attempts are used up. */
    @Transactional
    List<UUID> reapExpiredLeases() {
        List<UUID> failed =
                jdbc.sql(
                                """
                                UPDATE jobs SET status = 'FAILED', error_code = 'LEASE_EXPIRED',
                                       error_message = 'The worker stopped responding.',
                                       lease_owner = NULL, lease_until = NULL, finished_at = now(),
                                       updated_at = now()
                                 WHERE status = 'RUNNING' AND lease_until < now()
                                   AND attempt >= max_attempts
                                RETURNING id
                                """)
                        .query(UUID.class)
                        .list();
        List<UUID> requeued =
                jdbc.sql(
                                """
                                UPDATE jobs SET status = 'QUEUED', lease_owner = NULL,
                                       lease_until = NULL, run_after = now(), updated_at = now()
                                 WHERE status = 'RUNNING' AND lease_until < now()
                                RETURNING id
                                """)
                        .query(UUID.class)
                        .list();
        return java.util.stream.Stream.concat(failed.stream(), requeued.stream()).toList();
    }

    /** Cancels a job that is not running. Returns true if it was queued or paused. */
    boolean cancelIfNotRunning(UUID id, String reason) {
        return jdbc.sql(
                                """
                                UPDATE jobs SET status = 'CANCELLED', status_reason = :reason,
                                       cancel_requested = true, finished_at = now(), updated_at = now()
                                 WHERE id = :id AND status IN
                                       ('QUEUED','PAUSED_BUDGET','PAUSED_APPROVAL','PAUSED_BLOCKED','PAUSED_CHILD')
                                """)
                        .param("reason", truncate(reason))
                        .param("id", id)
                        .update()
                == 1;
    }

    /** Flags a running job for cancellation and wakes its worker. */
    boolean flagRunningForCancel(UUID id, String reason) {
        int rows =
                jdbc.sql(
                                "UPDATE jobs SET cancel_requested = true, status_reason = :reason,"
                                        + " updated_at = now() WHERE id = :id AND status = 'RUNNING'")
                        .param("reason", truncate(reason))
                        .param("id", id)
                        .update();
        if (rows == 1) {
            jdbc.sql("SELECT pg_notify('aisep_job_cancel', :id)")
                    .param("id", id.toString())
                    .query()
                    .singleRow();
        }
        return rows == 1;
    }

    boolean resume(UUID id) {
        return jdbc.sql(
                                """
                                UPDATE jobs SET status = 'QUEUED', status_reason = NULL,
                                       run_after = now(), updated_at = now()
                                 WHERE id = :id AND status IN
                                       ('PAUSED_BUDGET','PAUSED_APPROVAL','PAUSED_BLOCKED','PAUSED_CHILD')
                                """)
                        .param("id", id)
                        .update()
                == 1;
    }

    /**
     * Queues every job waiting in {@code PAUSED_CHILD} that has no unfinished child left. Run after a
     * child ends and by the reaper, so a child that ended just before its parent paused is not lost.
     * Waiting for a child is not a failed attempt, so the retry budget grows with each wake-up.
     */
    List<UUID> resumeParentsWithFinishedChildren() {
        return jdbc.sql(
                        """
                        UPDATE jobs p SET status = 'QUEUED', status_reason = NULL, run_after = now(), updated_at = now(),
                               max_attempts = LEAST(p.max_attempts + 1, 20)
                         WHERE p.status = 'PAUSED_CHILD'
                           AND NOT EXISTS (SELECT 1 FROM jobs c WHERE c.parent_job_id = p.id
                                            AND c.status NOT IN ('SUCCEEDED','FAILED','CANCELLED','CANCELLED_PERMISSION'))
                        RETURNING p.id
                        """)
                .query(UUID.class)
                .list();
    }

    /** Children of {@code parentId} that have not ended. */
    List<UUID> unfinishedChildren(UUID parentId) {
        return jdbc.sql(
                        """
                        SELECT id FROM jobs WHERE parent_job_id = :p
                           AND status NOT IN ('SUCCEEDED','FAILED','CANCELLED','CANCELLED_PERMISSION')
                        """)
                .param("p", parentId)
                .query(UUID.class)
                .list();
    }

    StepState step(UUID jobId, String stepKey) {
        return jdbc.sql(
                        "SELECT status, external_ref FROM job_steps WHERE job_id = :id AND step_key = :key")
                .param("id", jobId)
                .param("key", stepKey)
                .query(
                        (rs, n) ->
                                new StepState(
                                        stepKey,
                                        StepState.Status.valueOf(rs.getString(1)),
                                        rs.getString(2)))
                .optional()
                .orElse(StepState.none(stepKey));
    }

    void upsertStep(UUID jobId, String stepKey, StepState.Status status, @Nullable String ref) {
        jdbc.sql(
                        """
                        INSERT INTO job_steps (job_id, step_key, status, external_ref, updated_at)
                        VALUES (:id, :key, :status, :ref, now())
                        ON CONFLICT (job_id, step_key) DO UPDATE
                           SET status = EXCLUDED.status,
                               external_ref = COALESCE(EXCLUDED.external_ref, job_steps.external_ref),
                               updated_at = now()
                        """)
                .param("id", jobId)
                .param("key", stepKey)
                .param("status", status.name())
                .param("ref", ref)
                .update();
    }

    com.aisep.jobs.api.JobScheduler.Statistics statistics(Instant since) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status = 'QUEUED'),
                               count(*) FILTER (WHERE status = 'RUNNING'),
                               count(*) FILTER (WHERE status LIKE 'PAUSED%' AND status <> 'PAUSED_CHILD'),
                               count(*) FILTER (WHERE status IN ('FAILED','CANCELLED_PERMISSION') AND finished_at >= :since),
                               count(*) FILTER (WHERE status = 'SUCCEEDED' AND finished_at >= :since)
                        FROM jobs
                        """)
                .param("since", java.sql.Timestamp.from(since))
                .query((rs, n) -> new com.aisep.jobs.api.JobScheduler.Statistics(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        rs.getLong(4), rs.getLong(5)))
                .single();
    }

    JobEvent insertEvent(
            UUID jobId,
            @Nullable UUID projectId,
            @Nullable UUID requestedBy,
            String eventType,
            String payloadJson) {
        return jdbc.sql(
                        """
                        INSERT INTO job_events (job_id, project_id, user_id, event_type, payload, created_at)
                        VALUES (:job, :project, :user, :type, CAST(:payload AS jsonb), now())
                        RETURNING id, created_at
                        """)
                .param("job", jobId)
                .param("project", projectId)
                .param("user", requestedBy)
                .param("type", eventType)
                .param("payload", payloadJson)
                .query(
                        (rs, n) ->
                                new JobEvent(
                                        rs.getLong(1),
                                        jobId,
                                        projectId,
                                        requestedBy,
                                        eventType,
                                        payloadJson,
                                        rs.getTimestamp(2).toInstant()))
                .single();
    }

    /** Events of jobs requested by the user, or of the project's jobs, after an event ID (SSE replay). */
    List<JobEvent> eventsFor(@Nullable UUID userId, @Nullable UUID projectId, long afterId, int limit) {
        return jdbc.sql(
                        "SELECT id, job_id, project_id, user_id, event_type, payload::text, created_at FROM job_events"
                                + " WHERE id > :after AND (CAST(:u AS uuid) IS NULL OR user_id = :u)"
                                + " AND (CAST(:p AS uuid) IS NULL OR project_id = :p) ORDER BY id LIMIT :l")
                .param("after", afterId)
                .param("u", userId)
                .param("p", projectId)
                .param("l", limit)
                .query(
                        (rs, n) ->
                                new JobEvent(
                                        rs.getLong(1),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getObject(4, UUID.class),
                                        rs.getString(5),
                                        rs.getString(6),
                                        rs.getTimestamp(7).toInstant()))
                .list();
    }

    List<JobEvent> events(UUID jobId, long afterId) {
        return jdbc.sql(
                        "SELECT id, job_id, project_id, user_id, event_type, payload::text, created_at"
                                + " FROM job_events WHERE job_id = :job AND id > :after ORDER BY id")
                .param("job", jobId)
                .param("after", afterId)
                .query(
                        (rs, n) ->
                                new JobEvent(
                                        rs.getLong(1),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getObject(4, UUID.class),
                                        rs.getString(5),
                                        rs.getString(6),
                                        rs.getTimestamp(7).toInstant()))
                .list();
    }

    void recordAttempt(
            UUID jobId,
            int attempt,
            String owner,
            Instant startedAt,
            String outcome,
            @Nullable String error) {
        jdbc.sql(
                        """
                        INSERT INTO job_attempts (job_id, attempt, worker, started_at, finished_at,
                                                  outcome, error_message)
                        VALUES (:job, :attempt, :worker, :started, now(), :outcome, :error)
                        ON CONFLICT (job_id, attempt) DO NOTHING
                        """)
                .param("job", jobId)
                .param("attempt", attempt)
                .param("worker", owner)
                .param("started", Timestamp.from(startedAt))
                .param("outcome", outcome)
                .param("error", error == null ? null : truncate(error))
                .update();
    }

    private static String truncate(String text) {
        return text.length() <= 2000 ? text : text.substring(0, 2000);
    }

    /** Full row of {@code jobs}. */
    record JobRow(
            UUID id,
            String type,
            ConcurrencyClass concurrencyClass,
            JobStatus status,
            @Nullable UUID projectId,
            @Nullable UUID requestedBy,
            @Nullable UUID parentJobId,
            @Nullable String idempotencyKey,
            int priority,
            int attempt,
            int maxAttempts,
            boolean cancelRequested,
            String payloadJson,
            @Nullable String resultJson,
            @Nullable String statusReason,
            @Nullable String errorCode,
            @Nullable String errorMessage,
            String correlationId,
            Instant createdAt,
            @Nullable Instant startedAt,
            @Nullable Instant finishedAt) {

        static JobRow from(ResultSet rs) throws SQLException {
            Timestamp started = rs.getTimestamp("started_at");
            Timestamp finished = rs.getTimestamp("finished_at");
            return new JobRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("type"),
                    ConcurrencyClass.valueOf(rs.getString("concurrency_class")),
                    JobStatus.valueOf(rs.getString("status")),
                    rs.getObject("project_id", UUID.class),
                    rs.getObject("requested_by", UUID.class),
                    rs.getObject("parent_job_id", UUID.class),
                    rs.getString("idempotency_key"),
                    rs.getInt("priority"),
                    rs.getInt("attempt"),
                    rs.getInt("max_attempts"),
                    rs.getBoolean("cancel_requested"),
                    rs.getString("payload"),
                    rs.getString("result"),
                    rs.getString("status_reason"),
                    rs.getString("error_code"),
                    rs.getString("error_message"),
                    rs.getString("correlation_id"),
                    rs.getTimestamp("created_at").toInstant(),
                    started == null ? null : started.toInstant(),
                    finished == null ? null : finished.toInstant());
        }

        JobView toView() {
            return new JobView(
                    id,
                    type,
                    concurrencyClass,
                    status,
                    projectId,
                    requestedBy,
                    parentJobId,
                    attempt,
                    maxAttempts,
                    cancelRequested,
                    statusReason,
                    errorCode,
                    errorMessage,
                    resultJson,
                    correlationId,
                    createdAt,
                    startedAt,
                    finishedAt);
        }
    }
}
