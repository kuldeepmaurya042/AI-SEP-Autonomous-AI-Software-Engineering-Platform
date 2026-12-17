package com.aisep.project.api;

import com.aisep.access.api.ProjectRole;
import java.util.Optional;
import java.util.UUID;

/** Looking up projects and memberships (SDD 3.1: {@code ProjectDirectory}, {@code MembershipQuery}). */
public interface ProjectDirectory {

    Optional<ProjectSummary> find(UUID projectId);

    Optional<ProjectRole> roleOf(UUID projectId, UUID userId);

    /** Build and test commands from the project settings, for manual and agent-started runs (FR-EXE-014). */
    record Commands(java.util.List<String> build, java.util.List<String> test) {}

    Optional<Commands> commands(UUID projectId);

    /** Members of a project with their role (notification recipients, M17). */
    java.util.Map<UUID, ProjectRole> memberRoles(UUID projectId);

    /** The user's own memberships with their role, for projects that are not deleted (user dashboard, M17). */
    java.util.Map<UUID, ProjectRole> membershipsOf(UUID userId);

    /** Projects currently in one of {@code states}. */
    java.util.List<UUID> inStates(java.util.Set<ProjectState> states);

    /** The develop→test→fix cycle limit from the project settings (FR-ORC-014). */
    default int cycleLimit(UUID projectId) {
        return 5;
    }
}
