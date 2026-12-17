package com.aisep.scm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

/** Builds ZIP archives for tests, including hostile ones (traversal, links). */
public final class ZipFixtures {

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes);

    public ZipFixtures file(String name, String content) {
        return file(name, content.getBytes(StandardCharsets.UTF_8), 0100644);
    }

    public ZipFixtures file(String name, byte[] content, int mode) {
        try {
            ZipArchiveEntry e = new ZipArchiveEntry(name);
            e.setUnixMode(mode);
            zip.putArchiveEntry(e);
            zip.write(content);
            zip.closeArchiveEntry();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return this;
    }

    public ZipFixtures symlink(String name, String target) {
        return file(name, target.getBytes(StandardCharsets.UTF_8), 0120777);
    }

    public byte[] bytes() {
        try {
            zip.finish();
            zip.close();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return bytes.toByteArray();
    }

    public Path write(Path dir) {
        try {
            Path p = Files.createTempFile(dir, "fixture-", ".zip");
            Files.write(p, bytes());
            return p;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** A ZIP of a folder tree (e.g. a repository with its .git folder). */
    public static byte[] ofFolder(Path root, String prefix) {
        ZipFixtures z = new ZipFixtures();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).sorted().forEach(f -> {
                try {
                    z.file(prefix + root.relativize(f).toString().replace('\\', '/'), Files.readAllBytes(f), 0100644);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return z.bytes();
    }
}
