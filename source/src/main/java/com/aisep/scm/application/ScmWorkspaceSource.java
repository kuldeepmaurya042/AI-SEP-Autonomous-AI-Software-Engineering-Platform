package com.aisep.scm.application;

import com.aisep.execution.api.WorkspaceInput;
import com.aisep.execution.spi.WorkspaceSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Component;

/**
 * The sandbox's view of the source (SDD 8.3 "Snapshot in"): the files of the working copy without
 * {@code .git}, ignored files and links. No credentials are part of it (ADR-09).
 */
@Component
class ScmWorkspaceSource implements WorkspaceSource {

    private final RepositoryService repositories;

    ScmWorkspaceSource(RepositoryService repositories) {
        this.repositories = repositories;
    }

    @Override
    public Optional<String> commit(UUID projectId) {
        return repositories.existingWorkspace(projectId).flatMap(ws -> {
            try (org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(ws.toFile())) {
                var head = git.getRepository().resolve("HEAD");
                if (head == null) {
                    return Optional.empty();
                }
                boolean clean = git.status().call().isClean();
                return Optional.of(head.name() + (clean ? "" : "+changes"));
            } catch (java.io.IOException | org.eclipse.jgit.api.errors.GitAPIException e) {
                return Optional.empty();
            }
        });
    }

    @Override
    public Optional<WorkspaceInput> workspace(UUID projectId) {
        return repositories.existingWorkspace(projectId).map(ws -> visitor -> visit(ws, visitor));
    }

    static void visit(Path ws, WorkspaceInput.FileVisitor visitor) throws IOException {
        try (Git git = Git.open(ws.toFile()); TreeWalk tw = new TreeWalk(git.getRepository())) {
            tw.addTree(new FileTreeIterator(git.getRepository()));
            tw.setRecursive(false);
            while (tw.next()) {
                FileTreeIterator it = tw.getTree(0, FileTreeIterator.class);
                if (it.isEntryIgnored()) {
                    continue;
                }
                String path = tw.getPathString();
                FileMode mode = tw.getFileMode(0);
                if (mode.equals(FileMode.TREE)) {
                    if (!path.equals(".git") && !path.endsWith("/.git")) {
                        tw.enterSubtree();
                    }
                    continue;
                }
                Path file = ws.resolve(path);
                if (!mode.equals(FileMode.REGULAR_FILE) && !mode.equals(FileMode.EXECUTABLE_FILE)
                        || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    visitor.file(path, Files.size(file), mode.equals(FileMode.EXECUTABLE_FILE), in);
                }
            }
        }
    }
}
