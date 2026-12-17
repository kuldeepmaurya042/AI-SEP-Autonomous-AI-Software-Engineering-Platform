package com.aisep.requirements.api;

import java.util.List;
import java.util.UUID;

/** The project's architecture as other modules need it (orchestration checkpoints, release criteria). */
public interface ArchitectureQuery {

    /** Artifact type for approvals of the whole architecture package at the ARCHITECTURE checkpoint. */
    String PACKAGE_ARTIFACT = "architecture-package";

    /** Number of design artifacts with at least one version. */
    int artifactCount(UUID projectId);

    /** SHA-256 over the current artifact, diagram and ADR versions; changes with any of them. */
    String packageHash(UUID projectId);

    /** Keys of change requests still waiting for the Architect's answer. */
    List<String> openChangeRequests(UUID projectId);
}
