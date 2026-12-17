package com.aisep.ai.api;

import java.time.Duration;
import java.util.List;

/**
 * One model turn as the provider sees it: model, trusted system blocks, the conversation, the tools
 * offered and limits. Built by the gateway; business modules use {@link AiCall}.
 */
public record AiRequest(String modelId, List<AiContent.Text> system, List<AiContent.Message> messages,
        List<AiContent.ToolSpec> tools, int maxOutputTokens, Duration timeout, String correlationId) {

    public AiRequest {
        system = List.copyOf(system);
        messages = List.copyOf(messages);
        tools = List.copyOf(tools);
    }
}
