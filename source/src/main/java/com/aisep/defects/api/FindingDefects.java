package com.aisep.defects.api;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Defects raised for confirmed security findings (FR-SCN-006). */
public interface FindingDefects {

    /**
     * Raises a defect (DEFECT_RAISE) with source SECURITY_FINDING, linked to the finding; refused when
     * the finding already has an open defect. {@code agentRole} is null for a person. Returns the key.
     */
    String raiseForFinding(UUID actorId, @Nullable String agentRole, UUID projectId, String findingKey, String title,
            String severity, String description, String stepsToReproduce, @Nullable UUID sessionId, @Nullable UUID jobId);
}
