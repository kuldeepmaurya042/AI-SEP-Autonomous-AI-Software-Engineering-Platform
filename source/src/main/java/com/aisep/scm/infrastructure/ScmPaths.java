package com.aisep.scm.infrastructure;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Where Git data lives in artifact storage (SDD 8.2, 8.3): local bare repositories under
 * {@code repos/}, working copies under {@code workspaces/}, import scratch space under {@code tmp/scm}.
 * Only the JAR touches these folders.
 */
@Component
public class ScmPaths {

    private final Path root;

    ScmPaths(@Value("${aisep.storage.root:/var/lib/ai-sep/storage}") Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public Path bareRepository(UUID projectId) {
        return root.resolve("repos").resolve(projectId + ".git");
    }

    public Path workspace(UUID projectId) {
        return root.resolve("workspaces").resolve(projectId.toString());
    }

    public Path newScratch() {
        try {
            Path tmp = root.resolve("tmp").resolve("scm");
            Files.createDirectories(tmp);
            return Files.createTempDirectory(tmp, "import-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Removes a folder tree; links are removed, never followed. */
    public static void deleteTree(Path dir) {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                    if (exc instanceof java.nio.file.NoSuchFileException) {
                        return FileVisitResult.CONTINUE; // already gone
                    }
                    throw exc;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
