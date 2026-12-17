package com.aisep.approval.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * The current SHA-256 (hex) of an approvable artifact, so a decision is recorded against the version
 * the Owner saw and refused if the artifact changed meanwhile (FR-APR-006, -007). The requirements,
 * documents, orchestration and release modules each register one for their artifact types.
 */
public interface ArtifactHashSource {

    /** The artifact type, e.g. {@code baseline}. */
    String artifactType();

    /** The current hash, or empty when the artifact does not exist in that project. */
    Optional<String> currentHash(UUID projectId, String artifactId);
}
