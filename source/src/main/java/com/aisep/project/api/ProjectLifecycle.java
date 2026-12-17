package com.aisep.project.api;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Moves a project along the SRS 6.1 lifecycle. Later modules (requirements, approvals,
 * orchestration, release) call it; an illegal transition is refused (SDD 3.1: {@code ProjectLifecycle}).
 */
public interface ProjectLifecycle {

    /**
     * Moves the project from {@code expected} to {@code target}; fails if the project is in another
     * state or the transition is not allowed. {@code actorId} is null for system transitions.
     */
    void transition(UUID projectId, ProjectState expected, ProjectState target, @Nullable UUID actorId, String reason);
}
