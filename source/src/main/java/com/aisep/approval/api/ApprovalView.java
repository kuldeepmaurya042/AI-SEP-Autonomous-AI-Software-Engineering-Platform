package com.aisep.approval.api;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One approval request and its decision (FR-APR-006). {@code decision} is PENDING, APPROVED,
 * REJECTED, CHANGES_REQUESTED or SUPERSEDED (the artifact changed before a decision).
 */
public record ApprovalView(
        UUID id,
        UUID projectId,
        Checkpoint checkpoint,
        String artifactType,
        String artifactId,
        String artifactHash,
        String summary,
        @Nullable UUID requestedBy,
        Instant requestedAt,
        String decision,
        @Nullable UUID decidedBy,
        @Nullable String deciderRole,
        @Nullable String decisionType,
        @Nullable String comment,
        @Nullable Instant decidedAt) {}
