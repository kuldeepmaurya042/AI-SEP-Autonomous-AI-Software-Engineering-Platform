package com.aisep.execution.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("SEC-33")
class SafeTarExtractorTest {

    @TempDir Path dir;

    private interface Writer {
        void write(TarArchiveOutputStream out) throws IOException;
    }

    private Path tar(Writer writer) throws IOException {
        Path tar = Files.createTempFile(dir, "t", ".tar");
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(tar))) {
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            writer.write(out);
        }
        return tar;
    }

    private static void file(TarArchiveOutputStream out, String name, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        TarArchiveEntry e = new TarArchiveEntry(name);
        e.setSize(bytes.length);
        out.putArchiveEntry(e);
        out.write(bytes);
        out.closeArchiveEntry();
    }

    @Test
    void extractsRegularFilesWithNormalizedPaths() throws IOException {
        Path tar = tar(out -> {
            file(out, "./a.txt", "A");
            file(out, "sub/b.txt", "BB");
        });
        List<String> seen = new ArrayList<>();
        int n = SafeTarExtractor.extract(tar, 10, 100, (p, size, in) -> seen.add(p + ":" + new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        assertThat(n).isEqualTo(2);
        assertThat(seen).containsExactly("a.txt:A", "sub/b.txt:BB");
    }

    @Test
    void refusesTraversalAbsolutePathsLinksAndBombs() throws IOException {
        assertThatThrownBy(() -> SafeTarExtractor.extract(tar(out -> file(out, "../escape.txt", "x")), 10, 100, (p, s, in) -> {}))
                .isInstanceOf(SafeTarExtractor.UnsafeArchive.class);
        assertThatThrownBy(() -> SafeTarExtractor.extract(tar(out -> file(out, "a/../../escape.txt", "x")), 10, 100, (p, s, in) -> {}))
                .isInstanceOf(SafeTarExtractor.UnsafeArchive.class);
        assertThatThrownBy(() -> SafeTarExtractor.extract(tar(out -> {
            TarArchiveEntry abs = new TarArchiveEntry("/etc/passwd", true);
            abs.setSize(1);
            out.putArchiveEntry(abs);
            out.write('x');
            out.closeArchiveEntry();
        }), 10, 100, (p, s, in) -> {})).isInstanceOf(SafeTarExtractor.UnsafeArchive.class);
        assertThatThrownBy(() -> SafeTarExtractor.extract(tar(out -> {
            TarArchiveEntry link = new TarArchiveEntry("link", TarArchiveEntry.LF_SYMLINK);
            link.setLinkName("/etc/shadow");
            out.putArchiveEntry(link);
            out.closeArchiveEntry();
        }), 10, 100, (p, s, in) -> {})).isInstanceOf(SafeTarExtractor.UnsafeArchive.class).hasMessageContaining("Links");
        assertThatThrownBy(() -> SafeTarExtractor.extract(tar(out -> {
            for (int i = 0; i < 5; i++) {
                file(out, "f" + i, "x");
            }
        }), 3, 100, (p, s, in) -> {})).isInstanceOf(SafeTarExtractor.UnsafeArchive.class).hasMessageContaining("More than 3");
        assertThatThrownBy(() -> SafeTarExtractor.extract(tar(out -> file(out, "big", "x".repeat(500))), 10, 100, (p, s, in) -> {}))
                .isInstanceOf(SafeTarExtractor.UnsafeArchive.class).hasMessageContaining("exceeds");
    }
}
