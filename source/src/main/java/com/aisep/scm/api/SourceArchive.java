package com.aisep.scm.api;

import java.io.OutputStream;
import java.util.UUID;

/** The project's source at one commit as a ZIP archive (release packages, FR-RLS-005). */
public interface SourceArchive {

    /**
     * Writes every file of {@code commitSha} under the folder {@code prefix}; returns the number of
     * files. Throws when the commit is not in the project's repository.
     */
    int archive(UUID projectId, String commitSha, String prefix, OutputStream out);
}
