package com.aisep.ai.api;

/** Token counts reported by the provider for one call (FR-AI-014). */
public record AiUsage(long inputTokens, long outputTokens, long cacheWriteTokens, long cacheReadTokens) {

    public static final AiUsage ZERO = new AiUsage(0, 0, 0, 0);
}
