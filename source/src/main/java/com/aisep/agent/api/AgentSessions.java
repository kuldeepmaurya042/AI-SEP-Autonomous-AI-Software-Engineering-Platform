package com.aisep.agent.api;

import com.aisep.ai.api.AgentRole;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Starts agent sessions for modules that run agents (orchestration, requirements analysis). */
public interface AgentSessions {

    record Started(UUID sessionId, UUID jobId) {}

    /**
     * Starts a session of {@code role} for the user in the project after the access check for the
     * role's operation (BR-06). The session runs as a job; {@code taskId} links it to an
     * orchestration task when there is one.
     */
    Started start(UUID userId, UUID projectId, AgentRole role, String goal, @Nullable UUID taskId,
            @Nullable String idempotencyKey);

    /** How a session ended (or {@code RUNNING}); {@code detail} explains failures. */
    record Outcome(String status, @Nullable String detail) {}

    java.util.Optional<Outcome> outcome(UUID sessionId);
}
