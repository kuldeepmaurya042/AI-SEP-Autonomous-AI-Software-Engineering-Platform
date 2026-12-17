package com.aisep.scm.application;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Component;

import com.aisep.scm.api.SourceArchive;
import com.aisep.shared.Errors;

/**
 * {@link SourceArchive} read straight from the working copy's Git objects with JGit: the archive
 * holds exactly the committed tree, whatever the working directory contains. Symbolic links and
 * submodules are left out (their targets are not part of the commit's content).
 */
@Component
class SourceArchiveAdapter implements SourceArchive {

    private final RepositoryService repositories;

    SourceArchiveAdapter(RepositoryService repositories) {
        this.repositories = repositories;
    }

    @Override
    public int archive(UUID projectId, String commitSha, String prefix, OutputStream out) {
        if (!commitSha.matches("[0-9a-f]{40}") || !prefix.matches("[A-Za-z0-9._-]{1,100}")) {
            throw new Errors.BadRequest("INVALID_COMMIT", "A full commit SHA and a simple folder name are needed.");
        }
        Path ws = repositories.existingWorkspace(projectId)
                .orElseThrow(() -> new Errors.RuleViolation("NO_REPOSITORY", "The project has no repository."));
        int files = 0;
        try (Git git = Git.open(ws.toFile()); RevWalk walk = new RevWalk(git.getRepository());
                ZipOutputStream zip = new ZipOutputStream(new NonClosing(out))) {
            RevCommit commit;
            try {
                commit = walk.parseCommit(ObjectId.fromString(commitSha));
            } catch (org.eclipse.jgit.errors.MissingObjectException e) {
                throw new Errors.NotFound("The commit");
            }
            try (TreeWalk tree = new TreeWalk(git.getRepository())) {
                tree.addTree(commit.getTree());
                tree.setRecursive(true);
                while (tree.next()) {
                    FileMode mode = tree.getFileMode(0);
                    if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE) {
                        continue;
                    }
                    ZipEntry entry = new ZipEntry(prefix + "/" + tree.getPathString());
                    entry.setTime(commit.getCommitTime() * 1000L);
                    zip.putNextEntry(entry);
                    ObjectLoader loader = git.getRepository().open(tree.getObjectId(0));
                    loader.copyTo(zip);
                    zip.closeEntry();
                    files++;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    /** Lets the ZIP finish without closing the caller's stream. */
    private static final class NonClosing extends java.io.FilterOutputStream {
        NonClosing(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            flush();
        }
    }
}
