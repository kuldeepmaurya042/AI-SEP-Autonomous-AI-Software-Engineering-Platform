package com.aisep.execution.api;

import java.util.Optional;

/** Lookup of admin-registered images for other modules (FR-EXE-009). */
public interface SandboxImages {

    /** The digest of the active registered image with this name, if any. */
    Optional<String> activeDigest(String name);
}
