package com.aisep.jobs.spi;

import org.jspecify.annotations.Nullable;

/**
 * Executes jobs of one type. Implementations must be safe to run again after a crash: use the
 * step journal in {@link JobContext} around any non-idempotent external call (ERR-07).
 *
 * <p>Throw {@link RetryableJobException} for transient failures. Any other exception fails the
 * job without retry, so side effects are never repeated blindly.
 */
public interface JobHandler {

    /** The job type this handler executes, unique across the application. */
    String type();

    /**
     * The {@code Operation} (by name) this job performs on behalf of its requester, or null for a
     * system job. When set, the engine checks it before the job starts and whenever the requester's
     * rights change; the handler calls {@link JobContext#checkAccess()} before each further step.
     */
    default @Nullable String operation() {
        return null;
    }

    JobOutcome handle(JobContext context);

    /**
     * The payload of a retry of a failed or cancelled job of this type (ERR-13). A retry is a new job,
     * a new attempt with its own records; a handler whose payload names records of the failed attempt
     * (a sandbox run, for example) creates new ones here, in the retry's transaction, so the failed
     * attempt's logs and evidence stay as they were. It may refuse with a business exception when the
     * work can only be started again from where it was first requested. The default reuses the payload.
     */
    default String retryPayload(String payloadJson) {
        return payloadJson;
    }
}
