package com.aisep.access.spi;

import com.aisep.access.api.Operation;
import com.aisep.access.api.ProjectRole;
import java.util.Optional;
import java.util.UUID;

/**
 * Project membership and workflow state (SRS 4.4 steps 4 and 7), implemented by the project
 * module. Until one is installed, every project operation is denied.
 */
public interface ProjectAccessPolicy {

    /** True when the project exists; a missing project is reported as not found, never as forbidden. */
    boolean exists(UUID projectId);

    /** The user's role in the project, if a member; empty also when the project does not exist. */
    Optional<ProjectRole> memberRole(UUID projectId, UUID userId);

    /** True when the project's current workflow state permits the operation. */
    boolean stateAllows(UUID projectId, Operation operation);

    /**
     * The project's current state as a test of operations, read once, or empty when the project does
     * not exist. Lets one access check of many operations read the project only once.
     */
    default Optional<java.util.function.Predicate<Operation>> stateSnapshot(UUID projectId) {
        return exists(projectId) ? Optional.of(op -> stateAllows(projectId, op)) : Optional.empty();
    }
}
