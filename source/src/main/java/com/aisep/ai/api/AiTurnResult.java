package com.aisep.ai.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** The finished turn: what the model said, the tool calls it made, usage and the stop reason. */
public record AiTurnResult(String modelId, List<AiContent.Block> content, AiStopReason stopReason, AiUsage usage,
        @Nullable String providerRequestId) {

    public AiTurnResult {
        content = List.copyOf(content);
    }

    public String text() {
        StringBuilder sb = new StringBuilder();
        for (AiContent.Block b : content) {
            if (b instanceof AiContent.Text t) {
                sb.append(t.text());
            }
        }
        return sb.toString();
    }

    public List<AiContent.ToolCall> toolCalls() {
        return content.stream().filter(AiContent.ToolCall.class::isInstance).map(AiContent.ToolCall.class::cast).toList();
    }
}
