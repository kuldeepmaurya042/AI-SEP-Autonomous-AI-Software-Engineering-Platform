package com.aisep.execution.spi;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Told when a run's evidence is stored, before the run is marked finished, so results derived from
 * that evidence (test executions) exist when the waiting agent reads the run (BR-30). Returns a note
 * for the run detail, or null.
 */
public interface RunObserver {

    @Nullable String runFinished(UUID runId);
}
