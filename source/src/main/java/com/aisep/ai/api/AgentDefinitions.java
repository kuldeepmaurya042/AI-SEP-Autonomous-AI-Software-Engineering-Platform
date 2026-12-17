package com.aisep.ai.api;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Read access to agent definitions for the agent runtime (FR-AI-003). */
public interface AgentDefinitions {

    /** One immutable definition version. {@code modelId} is null until an administrator assigns a model. */
    record AgentDefinition(AgentRole role, int version, String systemPrompt, List<String> allowedTools,
            @Nullable String modelId, int maxSteps, int maxOutputTokens, Duration turnTimeout) {}

    AgentDefinition active(AgentRole role);

    Optional<AgentDefinition> version(AgentRole role, int version);
}
