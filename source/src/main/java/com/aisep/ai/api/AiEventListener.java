package com.aisep.ai.api;

/** Receives stream events on the calling (virtual) thread. */
@FunctionalInterface
public interface AiEventListener {

    AiEventListener NONE = event -> {};

    void on(AiEvent event);
}
