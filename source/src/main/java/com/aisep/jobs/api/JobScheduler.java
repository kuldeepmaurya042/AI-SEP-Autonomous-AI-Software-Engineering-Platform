package com.aisep.jobs.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Submits and controls jobs. Callers are responsible for authorizing the user before calling;
 * handlers re-authorize at every step.
 */
public interface JobScheduler {

    /**
     * Queues a job. If a job with the same requester and idempotency key exists, that job is
     * returned and nothing new is created (NFR-REL-03).
     */
    JobView submit(JobRequest request);

    Optional<JobView> find(UUID jobId);

    /**
     * Cancels a queued or paused job immediately; a running job is flagged and its worker stops
     * at the next check, within seconds.
     */
    void requestCancel(UUID jobId, String reason);

    /** Puts a paused job back in the queue. */
    void resume(UUID jobId);

    /** Retries a failed or cancelled job as a new job linked to the original (FR-ORC-016). */
    JobView retry(UUID jobId, String idempotencyKey);

    /** The user's most recent jobs, newest first (admin activity view, FR-USR-010). */
    List<JobView> recentForUser(UUID userId, int limit);

    /** Queue figures for the administrator dashboard (M17): current states and outcomes since the instant. */
    record Statistics(long queued, long running, long paused, long failedSince, long succeededSince) {}

    Statistics statistics(java.time.Instant since);

    /**
     * Re-checks at once whether this user's running jobs may continue, after the user lost a
     * capability or was deactivated or locked (BR-05). Returns how many running jobs were stopped.
     */
    int recheckAuthorization(UUID userId);

    /** Progress events of a job after the given event ID, oldest first (SSE replay). */
    List<JobEvent> events(UUID jobId, long afterEventId);

    /** Events of jobs the user requested, after an event ID, oldest first (SSE replay). */
    List<JobEvent> eventsForUser(UUID userId, long afterEventId, int limit);

    /** Events of the project's jobs, after an event ID, oldest first (SSE replay). */
    List<JobEvent> eventsForProject(UUID projectId, long afterEventId, int limit);
}
