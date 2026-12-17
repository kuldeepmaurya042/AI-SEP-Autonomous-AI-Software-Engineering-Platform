package com.aisep.scm.api;

import java.util.Optional;
import java.util.UUID;

/** Commits of a project's working copy, for modules that link to them (defects, FR-DEF-003). */
public interface CommitLookup {

    /** The full SHA of {@code shaOrPrefix} (at least 7 hex characters) when the working copy has it. */
    Optional<String> resolve(UUID projectId, String shaOrPrefix);

    /** True when {@code ancestor} is {@code descendant} or one of its ancestors (the build contains the fix). */
    boolean contains(UUID projectId, String descendant, String ancestor);
}
