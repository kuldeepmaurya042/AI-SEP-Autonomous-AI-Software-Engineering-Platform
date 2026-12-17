package com.aisep.scm.api;

import java.util.Optional;
import java.util.UUID;

/** Whether a project's working copy is ready, for pre-flight checks and delivery summaries. */
public interface SourceStatus {

    boolean ready(UUID projectId);

    /** Commit checked out in the working copy, if any. */
    Optional<String> headSha(UUID projectId);

    /** Number of pull/merge requests opened for the project. */
    int pullRequestCount(UUID projectId);
}
