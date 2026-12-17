package com.aisep.approval.api;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Checkpoint approvals for the workflow modules (requirements, orchestration, release). */
public interface Approvals {

    /** True when the checkpoint applies to the project in its autonomy mode and the admin policy (FR-APR-002..004). */
    boolean required(UUID projectId, Checkpoint checkpoint);

    /**
     * Opens an approval request for the current version of an artifact. Any open request for the
     * same checkpoint is superseded. The hash must match the artifact's current hash.
     */
    ApprovalView request(UUID projectId, Checkpoint checkpoint, String artifactType, String artifactId,
            String artifactHash, String summary, @Nullable UUID requestedBy);

    /**
     * True only when the latest request for this artifact at this checkpoint was approved for exactly
     * {@code currentHash}; any change to the artifact invalidates the approval (FR-APR-007).
     */
    boolean isApproved(UUID projectId, Checkpoint checkpoint, String artifactType, String artifactId, String currentHash);
}
