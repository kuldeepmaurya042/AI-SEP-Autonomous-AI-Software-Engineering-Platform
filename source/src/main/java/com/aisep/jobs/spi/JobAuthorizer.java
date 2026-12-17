package com.aisep.jobs.spi;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Re-checks, before every job step, that the requester may still perform the job's operation
 * (SRS BR-04, BR-05; SDD 5.4). Implemented by the access module. Jobs never store what a user could
 * do, only who requested them.
 */
public interface JobAuthorizer {

    /**
     * @param requestedBy the user who requested the job
     * @param operation name of the {@code Operation} the handler declares
     * @param projectId the job's project, if any
     * @return true when the step may run now
     */
    boolean mayProceed(UUID requestedBy, String operation, @Nullable UUID projectId);
}
