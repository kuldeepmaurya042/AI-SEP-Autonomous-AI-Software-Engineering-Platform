package com.aisep.ai.api;

import com.aisep.access.api.ContentScope;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A model turn requested by a business module (SDD 6.3). The gateway resolves the agent's active
 * definition (model and limits), checks the approved model, the opt-in for {@code contentScopes},
 * the budgets and the rate limit, scrubs secrets, calls the provider with retries and records usage.
 *
 * @param system trusted blocks: role prompt and platform rules (SDD 6.5 part 1)
 * @param messages the conversation; untrusted content is already wrapped by {@link UntrustedContent}
 * @param contentScopes every opt-in scope of project content inside the request (FR-AIG-004)
 */
public record AiCall(UUID userId, @Nullable UUID projectId, @Nullable UUID jobId, AgentRole agent,
        List<AiContent.Text> system, List<AiContent.Message> messages, List<AiContent.ToolSpec> tools,
        Set<ContentScope> contentScopes, String correlationId) {

    public AiCall {
        system = List.copyOf(system);
        messages = List.copyOf(messages);
        tools = List.copyOf(tools);
        contentScopes = Set.copyOf(contentScopes);
    }
}
