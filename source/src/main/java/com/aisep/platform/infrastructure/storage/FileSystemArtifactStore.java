package com.aisep.platform.infrastructure.storage;

import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.shared.Errors;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** {@link ArtifactStore} on the local filesystem below {@code aisep.storage.root}. */
@Component
class FileSystemArtifactStore implements ArtifactStore {

    static final Set<String> MUTABLE_AREAS =
            Set.of("incoming", "quarantine", "workspaces", "repos", "tmp", "bootstrap");

    private final Path root;
    private final Path realRoot;

    FileSystemArtifactStore(StorageProperties properties) {
        try {
            this.root = properties.root().toAbsolutePath().normalize();
            Files.createDirectories(root);
            restrictPermissions(root);
            this.realRoot = root.toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare storage root " + properties.root(), e);
        }
    }

    @Override
    public StoredArtifact store(String relativePath, InputStream content, long maxBytes) {
        Path target = resolve(relativePath);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new Errors.Conflict("ARTIFACT_EXISTS", "A file already exists at that location.");
        }
        Path temp = null;
        try {
            try {
                Files.createDirectories(target.getParent());
                temp = Files.createTempFile(target.getParent(), ".incoming-", ".tmp");
            } catch (IOException e) {
                throw storageFailure(e);
            }
            MessageDigest digest = sha256();
            long written;
            WriteGuard guard = new WriteGuard(Files.newOutputStream(temp));
            try (OutputStream out = new DigestOutputStream(guard, digest)) {
                written = copyWithLimit(content, out, maxBytes);
            } catch (IOException e) {
                // A failure while writing (or closing, which flushes) is the storage's; a failure while reading is the sender's.
                if (guard.failed) {
                    throw storageFailure(e);
                }
                throw e;
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            temp = null;
            return new StoredArtifact(
                    relativize(target), HexFormat.of().formatHex(digest.digest()), written);
        } catch (FileAlreadyExistsException e) {
            throw new Errors.Conflict("ARTIFACT_EXISTS", "A file already exists at that location.");
        } catch (IOException e) {
            if (e instanceof java.nio.file.AccessDeniedException || isNoSpace(e)) {
                throw storageFailure(e);
            }
            throw new UncheckedIOException("Cannot store artifact", e);
        } finally {
            if (temp != null) {
                deleteQuietly(temp);
            }
        }
    }

    @Override
    public InputStream open(String relativePath) {
        try {
            return Files.newInputStream(resolve(relativePath), LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            throw new Errors.NotFound("Artifact");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot open artifact", e);
        }
    }

    @Override
    public boolean exists(String relativePath) {
        return Files.exists(resolve(relativePath), LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public long size(String relativePath) {
        try {
            return Files.size(resolve(relativePath));
        } catch (NoSuchFileException e) {
            throw new Errors.NotFound("Artifact");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read artifact size", e);
        }
    }

    @Override
    public void deleteMutable(String relativePath) {
        Path target = resolve(relativePath);
        String area = root.relativize(target).getName(0).toString();
        if (!MUTABLE_AREAS.contains(area)) {
            throw new Errors.RuleViolation(
                    "IMMUTABLE_ARTIFACT", "Files in this area cannot be deleted.");
        }
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(target)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot delete artifact", e);
        }
    }

    @Override
    public Path pathFor(String relativePath) {
        return resolve(relativePath);
    }

    /** Resolves a relative path and refuses anything that could leave the storage root. */
    Path resolve(String relativePath) {
        if (relativePath.isBlank()
                || relativePath.indexOf('\0') >= 0
                || relativePath.indexOf('\\') >= 0
                || relativePath.startsWith("/")) {
            throw invalidPath();
        }
        Path candidate = root.resolve(relativePath).normalize();
        if (!candidate.startsWith(root) || candidate.equals(root)) {
            throw invalidPath();
        }
        for (Path segment : root.relativize(candidate)) {
            if (segment.toString().equals("..")) {
                throw invalidPath();
            }
        }
        Path existing = candidate;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing != null) {
            try {
                if (!existing.toRealPath().startsWith(realRoot)) {
                    throw invalidPath();
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot resolve artifact path", e);
            }
        }
        if (Files.isSymbolicLink(candidate)) {
            throw invalidPath();
        }
        return candidate;
    }

    private String relativize(Path path) {
        return root.relativize(path).toString();
    }

    private static Errors.BadRequest invalidPath() {
        return new Errors.BadRequest("INVALID_PATH", "The file path is not allowed.");
    }

    private static long copyWithLimit(InputStream in, OutputStream out, long maxBytes)
            throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new Errors.PayloadTooLarge("The file exceeds the size limit.");
            }
            out.write(buffer, 0, read);
        }
        return total;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static void restrictPermissions(Path directory) {
        try {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException | IOException e) {
            // Non-POSIX filesystems: permissions are managed by the installer.
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            // Best effort cleanup of a temporary file; nothing else depends on it.
        }
    }

    @Override
    public PurgeResult purgeProject(java.util.UUID projectId) {
        String name = projectId.toString();
        java.util.List<Path> trees = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> areas = Files.list(root)) {
            // Repositories and working copies belong to the scm module, which removes them under its own lock.
            for (Path area : areas.filter(Files::isDirectory)
                    .filter(a -> !Set.of("repos", "workspaces").contains(a.getFileName().toString())).toList()) {
                Path direct = area.resolve(name);
                if (Files.isDirectory(direct, LinkOption.NOFOLLOW_LINKS)) {
                    trees.add(direct);
                }
                try (java.util.stream.Stream<Path> subs = Files.list(area)) {
                    for (Path sub : subs.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                        Path nested = sub.resolve(name);
                        if (Files.isDirectory(nested, LinkOption.NOFOLLOW_LINKS)) {
                            trees.add(nested);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list the storage areas", e);
        }
        int files = 0;
        long bytes = 0;
        java.util.List<String> removed = new java.util.ArrayList<>();
        for (Path tree : trees) {
            Path real;
            try {
                real = tree.toRealPath(LinkOption.NOFOLLOW_LINKS);
            } catch (IOException e) {
                continue;
            }
            if (!real.startsWith(realRoot) || real.equals(realRoot)) {
                continue;
            }
            try (java.util.stream.Stream<Path> walk = Files.walk(real)) {
                // walk is lazy: collect first so a concurrent removal does not break the iteration midway
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    // Another listener (the scm module's) may remove the same working copies at the same time.
                    try {
                        long size = Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) ? Files.size(p) : -1;
                        if (Files.deleteIfExists(p) && size >= 0) {
                            files++;
                            bytes += size;
                        }
                    } catch (NoSuchFileException gone) {
                        // removed meanwhile
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot remove " + relativize(tree), e);
            }
            removed.add(relativize(tree));
        }
        return new PurgeResult(files, bytes, java.util.List.copyOf(removed));
    }

    @Override
    public VolumeStatus volume() {
        try {
            java.nio.file.FileStore store = Files.getFileStore(root);
            return new VolumeStatus(store.getTotalSpace(), store.getUsableSpace());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("The storage volume could not be read", e);
        }
    }

    private static boolean isNoSpace(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String m = t.getMessage();
            if (m != null && (m.contains("No space left on device") || m.contains("Disk quota exceeded")
                    || m.contains("Read-only file system"))) {
                return true;
            }
        }
        return false;
    }

    private static ArtifactStore.StorageUnavailable storageFailure(IOException e) {
        String reason = isNoSpace(e) ? (String.valueOf(e.getMessage()).contains("Read-only") ? "read-only" : "no space left")
                : e instanceof java.nio.file.AccessDeniedException ? "permission denied" : "write failed";
        return new ArtifactStore.StorageUnavailable(reason, e);
    }

    /** Remembers whether the underlying file stream failed, to tell storage failures from upload failures. */
    private static final class WriteGuard extends java.io.FilterOutputStream {
        boolean failed;

        WriteGuard(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            try {
                out.write(b, off, len);
            } catch (IOException e) {
                failed = true;
                throw e;
            }
        }

        @Override
        public void write(int b) throws IOException {
            try {
                out.write(b);
            } catch (IOException e) {
                failed = true;
                throw e;
            }
        }

        @Override
        public void flush() throws IOException {
            try {
                out.flush();
            } catch (IOException e) {
                failed = true;
                throw e;
            }
        }

        @Override
        public void close() throws IOException {
            try {
                out.close();
            } catch (IOException e) {
                failed = true;
                throw e;
            }
        }
    }
}
