package com.aisep.scm.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.execution.spi.WorkspaceSink;
import com.aisep.scm.domain.SafePaths;
import com.aisep.scm.domain.ScmErrors;
import com.aisep.scm.infrastructure.WorkspaceFileSystem;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.WorkingTreeOptions;
import org.eclipse.jgit.util.FS;
import org.springframework.stereotype.Component;

/**
 * Snapshot out (SDD 8.3, D-126): the source tree a Developer run left behind goes back into the
 * working copy, uncommitted. The archive is unpacked into a staging folder first with the same path
 * rules as imports (no escapes, no links, nothing inside {@code .git}); files the repository
 * ignores, such as build output, are not taken back. Files that existed before and are gone from
 * the archive are deleted; ignored files of the working copy are left alone.
 */
@Component
class ScmWorkspaceSink implements WorkspaceSink {

    private final RepositoryService repositories;
    private final AccessDecisions access;

    ScmWorkspaceSink(RepositoryService repositories, AccessDecisions access) {
        this.repositories = repositories;
        this.access = access;
    }

    @Override
    public Applied apply(UUID projectId, UUID actorId, Path tar, int maxEntries, long maxBytes) throws IOException {
        access.require(AccessRequest.of(actorId, Operation.CODE_WRITE, projectId));
        Path ws = repositories.existingWorkspace(projectId)
                .orElseThrow(() -> new IOException("the project has no working copy"));
        Path staging = Files.createTempDirectory("aisep-out-");
        try {
            unpack(tar, staging, maxEntries, maxBytes);
            try {
                return repositories.locked(projectId, () -> {
                    try {
                        return merge(ws, staging);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
            } catch (java.io.UncheckedIOException e) {
                throw e.getCause();
            }
        } finally {
            deleteTree(staging);
        }
    }

    /** Unpacks regular files only; refuses unsafe paths and enforces the entry and size limits. */
    static void unpack(Path tar, Path staging, int maxEntries, long maxBytes) throws IOException {
        long total = 0;
        int count = 0;
        try (InputStream raw = Files.newInputStream(tar); TarArchiveInputStream in = new TarArchiveInputStream(raw)) {
            TarArchiveEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (++count > maxEntries) {
                    throw new IOException("the source tree has more than " + maxEntries + " entries");
                }
                byte flag = e.getLinkFlag();
                if (e.isDirectory() || flag != TarArchiveEntry.LF_NORMAL && flag != TarArchiveEntry.LF_OLDNORM
                        && flag != TarArchiveEntry.LF_CONTIG) {
                    continue; // directories are implied; links and devices are never taken back
                }
                String name = e.getName();
                while (name.startsWith("./")) {
                    name = name.substring(2);
                }
                String path = SafePaths.normalize(name);
                if (SafePaths.isGitInternal(path)) {
                    continue;
                }
                Path out = staging.resolve(path).normalize();
                if (!out.startsWith(staging)) {
                    throw new ScmErrors.UnsafeContent("UNSAFE_PATH", "The path \"" + path + "\" is not allowed.");
                }
                Files.createDirectories(out.getParent());
                try (OutputStream os = Files.newOutputStream(out)) {
                    long left = maxBytes - total;
                    long n = in.transferTo(new LimitedStream(os, left));
                    total += n;
                }
                if ((e.getMode() & 0100) != 0) {
                    out.toFile().setExecutable(true, false);
                }
            }
        }
    }

    private static Applied merge(Path ws, Path staging) throws IOException {
        WorkspaceFileSystem target = new WorkspaceFileSystem(ws, Long.MAX_VALUE, Long.MAX_VALUE);
        Map<String, Path> before = new LinkedHashMap<>();
        ScmWorkspaceSource.visit(ws, (path, size, executable, in) -> before.put(path, ws.resolve(path)));
        Map<String, Path> after = new LinkedHashMap<>();
        try (Git git = Git.open(ws.toFile()); TreeWalk tw = new TreeWalk(git.getRepository())) {
            WorkingTreeOptions options = git.getRepository().getConfig().get(WorkingTreeOptions.KEY);
            tw.addTree(new FileTreeIterator(staging.toFile(), FS.DETECTED, options));
            while (tw.next()) {
                FileTreeIterator it = tw.getTree(0, FileTreeIterator.class);
                if (it.isEntryIgnored()) {
                    continue;
                }
                String path = tw.getPathString();
                if (tw.getFileMode(0).equals(FileMode.TREE)) {
                    tw.enterSubtree();
                    continue;
                }
                after.put(path, staging.resolve(path));
            }
        }
        int added = 0;
        int changed = 0;
        int deleted = 0;
        for (Map.Entry<String, Path> e : after.entrySet()) {
            Path existing = before.get(e.getKey());
            if (existing != null && Files.mismatch(existing, e.getValue()) == -1L) {
                continue;
            }
            Path dest = target.resolve(e.getKey());
            if (Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                continue; // a folder in the working copy is not replaced by a file
            }
            Files.createDirectories(dest.getParent());
            target.resolve(e.getKey()); // re-checks the parents just created for links
            Files.copy(e.getValue(), dest, StandardCopyOption.REPLACE_EXISTING);
            if (Files.isExecutable(e.getValue())) {
                dest.toFile().setExecutable(true, false);
            }
            if (existing == null) {
                added++;
            } else {
                changed++;
            }
        }
        for (Map.Entry<String, Path> e : before.entrySet()) {
            if (!Files.exists(staging.resolve(e.getKey()), LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target.resolve(e.getKey()));
                deleted++;
            }
        }
        return new Applied(added, changed, deleted);
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> s = Files.walk(root)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // temporary folder
                }
            });
        } catch (IOException ignored) {
            // temporary folder
        }
    }

    /** Fails once more than {@code limit} bytes are written. */
    private static final class LimitedStream extends OutputStream {
        private final OutputStream out;
        private long left;

        LimitedStream(OutputStream out, long limit) {
            this.out = out;
            this.left = limit;
        }

        @Override
        public void write(int b) throws IOException {
            check(1);
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            check(len);
            out.write(b, off, len);
        }

        private void check(int n) throws IOException {
            left -= n;
            if (left < 0) {
                throw new IOException("the source tree exceeds the size limit");
            }
        }
    }
}
