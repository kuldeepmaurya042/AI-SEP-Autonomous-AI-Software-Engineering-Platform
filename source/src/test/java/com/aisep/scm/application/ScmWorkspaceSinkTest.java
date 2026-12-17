package com.aisep.scm.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unpacking the source tree of a run before it reaches the working copy (snapshot out, SEC-33). */
@Tag("FR-EXE-008") @Tag("SEC-33")
class ScmWorkspaceSinkTest {

    @TempDir Path dir;

    private Path tar(Object... nameContent) throws IOException {
        Path tar = dir.resolve("out-" + System.nanoTime() + ".tar");
        try (OutputStream os = Files.newOutputStream(tar); TarArchiveOutputStream out = new TarArchiveOutputStream(os)) {
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (int i = 0; i < nameContent.length; i += 2) {
                String name = (String) nameContent[i];
                Object content = nameContent[i + 1];
                TarArchiveEntry e;
                if (content instanceof Link link) {
                    e = new TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK);
                    e.setLinkName(link.target());
                    out.putArchiveEntry(e);
                } else if (name.endsWith("/")) {
                    e = new TarArchiveEntry(name);
                    out.putArchiveEntry(e);
                } else {
                    byte[] bytes = ((String) content).getBytes(StandardCharsets.UTF_8);
                    e = new TarArchiveEntry(name);
                    e.setSize(bytes.length);
                    e.setMode(name.endsWith(".sh") ? 0100755 : 0100644);
                    out.putArchiveEntry(e);
                    out.write(bytes);
                }
                out.closeArchiveEntry();
            }
        }
        return tar;
    }

    private record Link(String target) {}

    @Test
    void regularFilesAreUnpackedWithoutGitInternalsOrLinks() throws IOException {
        Path staging = Files.createDirectory(dir.resolve("s1"));
        ScmWorkspaceSink.unpack(tar("./", "", "./src/", "", "./src/A.java", "class A {}", "./run.sh", "echo",
                "./.git/config", "[core]", "./link", new Link("/etc/passwd")), staging, 100, 10_000);
        assertThat(staging.resolve("src/A.java")).hasContent("class A {}");
        assertThat(Files.isExecutable(staging.resolve("run.sh"))).isTrue();
        assertThat(staging.resolve(".git")).doesNotExist();
        assertThat(staging.resolve("link")).doesNotExist();
    }

    @Test
    void escapingPathsAndOversizedTreesAreRefused() throws IOException {
        Path s2 = Files.createDirectory(dir.resolve("s2"));
        assertThatThrownBy(() -> ScmWorkspaceSink.unpack(tar("../evil.txt", "x"), s2, 100, 10_000))
                .isInstanceOf(ScmErrors.UnsafeContent.class);
        Path s3 = Files.createDirectory(dir.resolve("s3"));
        assertThatThrownBy(() -> ScmWorkspaceSink.unpack(tar("src/../../x", "x"), s3, 100, 10_000))
                .isInstanceOf(ScmErrors.UnsafeContent.class);
        Path s4 = Files.createDirectory(dir.resolve("s4"));
        assertThatThrownBy(() -> ScmWorkspaceSink.unpack(tar("a.txt", "0123456789", "b.txt", "0123456789"), s4, 100, 15))
                .hasMessageContaining("size limit");
        Path s5 = Files.createDirectory(dir.resolve("s5"));
        assertThatThrownBy(() -> ScmWorkspaceSink.unpack(tar("a.txt", "1", "b.txt", "2", "c.txt", "3"), s5, 2, 10_000))
                .hasMessageContaining("more than 2 entries");
    }
}
