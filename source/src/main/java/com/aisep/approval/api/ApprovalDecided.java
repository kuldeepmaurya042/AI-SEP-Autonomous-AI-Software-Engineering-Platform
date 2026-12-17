package com.aisep.approval.api;

import java.util.UUID;

/** Published when a checkpoint decision is recorded, so the workflow can resume or rework. */
public record ApprovalDecided(UUID approvalId, UUID projectId, Checkpoint checkpoint, Decision decision,
        String artifactType, String artifactId, String artifactHash, @org.jspecify.annotations.Nullable String comment) {}
