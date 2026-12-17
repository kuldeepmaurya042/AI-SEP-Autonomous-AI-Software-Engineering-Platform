package com.aisep.execution.api;

import java.time.Instant;
import java.util.Optional;

/**
 * The only way AI-SEP runs untrusted code (FR-EXE-001, FR-EXE-002, FR-EXE-015). v1 implements it
 * with the Docker Engine API on a separate execution host; a Podman host, an Anthropic-managed or
 * another remote environment can implement it later without changing callers.
 */
public interface ExecutionEnvironment {

    /** Callbacks while a run is in progress. */
    interface RunControl {
        /** Polled about once a second; true stops the run with CANCELLED. */
        boolean cancelRequested();

        /** Each line of output, as it arrives (for streaming to the UI). */
        default void onOutput(String line) {}
    }

    /** Runs one sandbox to completion and removes it; never throws for tool failures. */
    RunResult run(RunSpec spec, RunControl control);

    /** True when the execution host answers. */
    boolean available();

    /** The digest of an image present on the execution host, for registration (FR-EXE-009). */
    Optional<String> imageDigest(String reference);

    /**
     * Streams a registered image as a {@code docker save} archive, for image scans that run in a
     * scanner sandbox (FR-SCN-003). The caller closes the stream.
     */
    default java.io.InputStream saveImage(String digest) {
        throw new UnsupportedOperationException("This execution environment cannot export images");
    }

    /** Removes sandboxes and networks whose expiry label is before {@code now} (FR-EXE-013). Returns how many. */
    int reapExpired(Instant now);
}
