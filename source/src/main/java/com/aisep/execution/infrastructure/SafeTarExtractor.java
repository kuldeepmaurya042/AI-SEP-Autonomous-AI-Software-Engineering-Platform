package com.aisep.execution.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * Reads regular files out of a tar while refusing path traversal, absolute paths, links, devices,
 * too many entries and too many bytes in total (SEC-33). Directories are skipped.
 */
public final class SafeTarExtractor {

    public interface Sink {
        void file(String relativePath, long size, InputStream content) throws IOException;
    }

    /** The archive broke a safety rule. */
    public static final class UnsafeArchive extends IOException {
        private static final long serialVersionUID = 1L;

        UnsafeArchive(String message) {
            super(message);
        }
    }

    private SafeTarExtractor() {}

    public static int extract(Path tar, int maxEntries, long maxTotalBytes, Sink sink) throws IOException {
        int count = 0;
        long total = 0;
        try (TarArchiveInputStream in = new TarArchiveInputStream(Files.newInputStream(tar))) {
            TarArchiveEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                if (entry.isSymbolicLink() || entry.isLink() || entry.isCharacterDevice() || entry.isBlockDevice()
                        || entry.isFIFO() || !entry.isFile()) {
                    throw new UnsafeArchive("Links and special files are not accepted: " + entry.getName());
                }
                String path;
                try {
                    path = WorkspacePaths.normalize(entry.getName());
                } catch (IllegalArgumentException e) {
                    throw new UnsafeArchive(e.getMessage());
                }
                if (++count > maxEntries) {
                    throw new UnsafeArchive("More than " + maxEntries + " files");
                }
                total += entry.getSize();
                if (entry.getSize() < 0 || total > maxTotalBytes) {
                    throw new UnsafeArchive("Archive content exceeds " + maxTotalBytes + " bytes");
                }
                sink.file(path, entry.getSize(), new BoundedInputStream(in, entry.getSize()));
            }
        }
        return count;
    }

    /** Never reads past the declared entry size. */
    private static final class BoundedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        BoundedInputStream(InputStream in, long size) {
            this.in = in;
            this.remaining = size;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = in.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }

        @Override
        public void close() {
            // the archive stream is closed by the extractor
        }
    }
}
