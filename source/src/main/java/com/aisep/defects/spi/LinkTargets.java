package com.aisep.defects.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * Resolves link targets owned by another module (FR-DEF-003): security testing resolves
 * {@code FINDING} keys. The defects module never reads that module's tables.
 */
public interface LinkTargets {

    /** The link type served, for example {@code FINDING}. */
    String linkType();

    /** The label of {@code target} when it exists in the project. */
    Optional<String> resolve(UUID projectId, String target);
}
