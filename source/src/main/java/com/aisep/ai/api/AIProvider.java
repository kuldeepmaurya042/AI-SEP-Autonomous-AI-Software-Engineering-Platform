package com.aisep.ai.api;

import java.util.function.BooleanSupplier;

/**
 * The only AI interface below the gateway (FR-AI-001, SDD 6.1). One implementation per vendor; v1
 * ships Claude on the direct Anthropic API. Callers above the gateway use {@link AiGateway}.
 */
public interface AIProvider {

    /** Provider name for logs and settings, e.g. {@code anthropic}. */
    String name();

    /** True when credentials are configured. */
    boolean configured();

    /**
     * Runs one model turn, streaming events to the listener on the calling thread. Returns when
     * the turn ends; throws {@link AiProviderException} on failure. {@code cancelled} is polled
     * between events; when it turns true the stream is closed and the turn ends CANCELLED.
     */
    AiTurnResult converse(AiRequest request, AiEventListener listener, BooleanSupplier cancelled);

    /** Confirms a model identifier with the provider (FR-AI-006). */
    ModelCheck validateModel(String modelId);

    ProviderCapabilities capabilities();

    record ModelCheck(boolean valid, String modelId, String displayName, Long contextWindow, Long maxOutputTokens,
            String detail) {}

    record ProviderCapabilities(boolean streaming, boolean strictTools, boolean promptCaching) {}
}
