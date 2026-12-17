package com.aisep.jobs.spi;

import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What a running job can see and do. */
public interface JobContext {

    UUID jobId();

    String jobType();

    String payloadJson();

    /** 1 for the first attempt. */
    int attempt();

    @Nullable UUID projectId();

    @Nullable UUID requestedBy();

    String correlationId();

    /** True once cancellation was requested; long-running work checks this regularly. */
    boolean cancelRequested();

    /**
     * Re-runs the access decision for the job's operation against the requester's current rights.
     * Returns false (and flags the job for cancellation with {@code CANCELLED_PERMISSION}) when the
     * requester may no longer proceed; the handler must then stop without further side effects.
     * System jobs without an operation always pass.
     */
    boolean checkAccess();

    /** True once a check found the requester no longer authorized. */
    boolean permissionRevoked();

    /** State of a journaled step from this or an earlier attempt. */
    StepState step(String stepKey);

    /** Records that a non-idempotent step is about to run. Call before the external call. */
    void stepStarted(String stepKey);

    /** Records that the step finished, with an optional external reference (commit SHA, PR URL). */
    void stepCompleted(String stepKey, @Nullable String externalRef);

    /** Publishes a progress event to the job's event stream. */
    void progress(String eventType, Map<String, Object> payload);
}
