package com.aisep.execution.spi;

import com.aisep.execution.api.WorkspaceInput;
import java.util.Optional;
import java.util.UUID;

/** Supplies the project's working copy for a run; the source control module implements it (M10). */
public interface WorkspaceSource {

    /** The project's current source tree, or empty when the project has no repository yet. */
    Optional<WorkspaceInput> workspace(UUID projectId);

    /** The commit the working copy is at, with {@code +changes} when it has uncommitted changes (FR-TST-004). */
    default Optional<String> commit(UUID projectId) {
        return Optional.empty();
    }
}
