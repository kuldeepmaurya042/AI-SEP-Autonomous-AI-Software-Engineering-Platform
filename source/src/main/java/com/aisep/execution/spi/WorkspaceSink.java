package com.aisep.execution.spi;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Takes back the source tree of a read-write (Developer) run (SDD 8.3 "Snapshot out"); the source
 * control module implements it. Changes land in the working copy uncommitted: committing stays an
 * explicit step of the Developer.
 */
public interface WorkspaceSink {

    record Applied(int added, int changed, int deleted) {
        public String describe() {
            return added + changed + deleted == 0 ? "the run changed no source file"
                    : "source changes taken back: " + added + " added, " + changed + " changed, " + deleted + " deleted";
        }
    }

    /**
     * Applies the files of {@code tar} (paths relative to the source root) to the project's working
     * copy, provided {@code actorId} may still write code there (FR-SCM-015).
     */
    Applied apply(UUID projectId, UUID actorId, Path tar, int maxEntries, long maxBytes) throws IOException;
}
