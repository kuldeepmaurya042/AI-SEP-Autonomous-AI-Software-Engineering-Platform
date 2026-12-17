package com.aisep.ai.api;

/** Why the model ended its turn, in provider-neutral terms. */
public enum AiStopReason {
    END_TURN,
    TOOL_USE,
    MAX_TOKENS,
    STOP_SEQUENCE,
    PAUSE_TURN,
    REFUSAL,
    CONTEXT_EXCEEDED,
    CANCELLED,
    OTHER
}
