package com.aisep.orchestration.api;

import java.util.UUID;

/**
 * The develop→test→fix loop (FR-ORC-014). Testing, defects and security testing call it when work
 * must go back to development; the engine counts the cycles and pauses for the Owner at the limit.
 */
public interface FixLoop {

    /** Asks for a fix task in the development stage. Returns false when the cycle limit paused the project. */
    boolean requestFix(UUID projectId, String title, String description, UUID requestedBy);
}
