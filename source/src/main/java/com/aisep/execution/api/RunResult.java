package com.aisep.execution.api;

import java.nio.file.Path;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * What a sandbox run produced (FR-EXE-011, ERR-08).
 *
 * @param logFile combined stdout/stderr, a temporary file the caller stores as evidence
 * @param reportsTar tar of {@code /workspace/reports}, or null when the run produced none
 * @param workspaceTar tar of {@code /workspace/src} after a read-write run (snapshot out, SDD 8.3), else null
 */
public record RunResult(
        Outcome outcome,
        @Nullable Integer exitCode,
        Duration duration,
        @Nullable Long peakMemoryBytes,
        Path logFile,
        @Nullable Path reportsTar,
        String detail,
        @Nullable Path workspaceTar) {

    /**
     * How a run ended; only INFRASTRUCTURE_ERROR is retried, once (ERR-08). ENVIRONMENT_FAILED: a test
     * environment service did not become ready, so the tests did not run (a project problem, not retried).
     */
    public enum Outcome { EXITED, TIMED_OUT, LIMIT_EXCEEDED, CANCELLED, INFRASTRUCTURE_ERROR, ENVIRONMENT_FAILED }
}
