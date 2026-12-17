package com.aisep.documents.api;

import java.io.InputStream;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/** The current generated documents of a project and their files, for release evaluation and packaging. */
public interface DocumentQuery {

    record CurrentVersion(String type, String documentNumber, UUID documentId, UUID versionId, int versionNo, String status,
            @Nullable String commitSha, String contentHash, int missingEvidence, @Nullable String reviewReason) {}

    record FileInfo(String format, String fileName, String sha256, long sizeBytes) {}

    /** The current version of every generated document, after flagging versions whose inputs changed (FR-DGN-008). */
    List<CurrentVersion> current(UUID projectId);

    List<FileInfo> files(UUID versionId);

    InputStream open(UUID versionId, String fileName);
}
