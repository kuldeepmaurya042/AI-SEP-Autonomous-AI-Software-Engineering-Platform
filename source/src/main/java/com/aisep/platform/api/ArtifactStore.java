package com.aisep.platform.api;

import java.io.InputStream;
import java.nio.file.Path;

/**
 * Stores files below the configured storage root. Paths are always relative to that root so the
 * directory can be moved (SDD 12.4). Implementations reject any path that would escape the root.
 *
 * <p>Areas {@code incoming/}, {@code quarantine/}, {@code workspaces/}, {@code repos/}, {@code
 * tmp/} and {@code bootstrap/} are mutable; every other area (documents, evidence, generated,
 * releases, templates) is write-once.
 */
public interface ArtifactStore {

    /**
     * Writes a new file and returns its hash and size. Fails if the file already exists or the
     * content exceeds {@code maxBytes}; in both cases nothing is left behind.
     */
    StoredArtifact store(String relativePath, InputStream content, long maxBytes);

    /** Opens an existing file for reading. The caller closes the stream. */
    InputStream open(String relativePath);

    boolean exists(String relativePath);

    long size(String relativePath);

    /** Deletes a file or directory tree in a mutable area. Write-once areas are refused. */
    void deleteMutable(String relativePath);

    /**
     * Removes every file of a hard-deleted project in every area, write-once areas included: each
     * {@code <area>/<projectId>} and {@code <area>/<sub-area>/<projectId>} tree (DATA-08). Only for the
     * administrator's hard delete, after the project's database rows are gone. {@code repos/} and
     * {@code workspaces/} are left to the scm module, which removes them under its repository lock.
     *
     * @return how many files were removed and their total size
     */
    PurgeResult purgeProject(java.util.UUID projectId);

    record PurgeResult(int files, long bytes, java.util.List<String> trees) {}

    /**
     * Absolute filesystem path for libraries that need one (for example Git working copies). The
     * path is validated exactly like every other operation.
     */
    Path pathFor(String relativePath);

    /** Size and free space of the volume holding the storage root, in bytes (admin dashboard, M17). */
    record VolumeStatus(long totalBytes, long usableBytes) {}

    VolumeStatus volume();

    /**
     * The storage volume is full or cannot be written (ERR-11). Uploads, renders and other writes fail
     * with this clear cause; readiness reports the storage down until an administrator frees space.
     */
    final class StorageUnavailable extends com.aisep.shared.AisepException {
        private static final long serialVersionUID = 1L;

        public StorageUnavailable(String reason, Throwable cause) {
            super("STORAGE_UNAVAILABLE", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "The file storage cannot accept files (" + reason + "). An administrator must free space or fix the storage.",
                    cause);
        }
    }
}
