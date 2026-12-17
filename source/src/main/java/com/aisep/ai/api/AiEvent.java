package com.aisep.ai.api;

import java.time.Duration;

/** Events of one model turn, pushed to an {@link AiEventListener} while the turn streams (FR-AI-008). */
public sealed interface AiEvent {

    record TextDelta(String text) implements AiEvent {}

    record ToolCallReceived(AiContent.ToolCall call) implements AiEvent {}

    record UsageReported(AiUsage usage) implements AiEvent {}

    record Stopped(AiStopReason reason) implements AiEvent {}

    /** The turn failed and will be tried again after {@code delay}; text shown so far is discarded. */
    record Retrying(int attempt, Duration delay, String reason) implements AiEvent {}
}
