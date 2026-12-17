package com.aisep.intake.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The content signature must agree with the extension (FR-DOC-003). */
class ContentTypeDetectorTest {

    private final ContentTypeDetector detector = new ContentTypeDetector();

    @TempDir Path dir;

    private Path fixture(String name) throws Exception {
        Path target = dir.resolve(name);
        try (var in = getClass().getResourceAsStream("/intake/" + name)) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    @ParameterizedTest
    @Tag("FR-DOC-003")
    @CsvSource({"requirements.pdf,pdf", "payments.docx,docx", "backlog.xlsx,xlsx", "vision.pptx,pptx", "scan.png,png",
            "notes.md,md"})
    void acceptsFilesWhoseContentMatchesTheExtension(String name, String ext) throws Exception {
        assertThat(detector.check(fixture(name), ext)).isNotBlank();
    }

    @Test
    @Tag("FR-DOC-003")
    void rejectsARenamedFile() throws Exception {
        Path pdf = fixture("requirements.pdf");
        assertThatThrownBy(() -> detector.check(pdf, "docx")).isInstanceOf(ContentTypeDetector.Mismatch.class);
        Path png = fixture("scan.png");
        assertThatThrownBy(() -> detector.check(png, "pdf")).isInstanceOf(ContentTypeDetector.Mismatch.class);
        Path docx = fixture("payments.docx");
        assertThatThrownBy(() -> detector.check(docx, "xlsx")).as("a zip with the wrong main part")
                .isInstanceOf(ContentTypeDetector.Mismatch.class);
    }

    @Test
    @Tag("FR-DOC-003")
    void rejectsBinaryContentNamedAsText() throws Exception {
        Path exe = dir.resolve("tool.txt");
        Files.write(exe, new byte[] {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0, (byte) 0xff, (byte) 0xfe, 0, 0});
        assertThatThrownBy(() -> detector.check(exe, "txt")).isInstanceOf(ContentTypeDetector.Mismatch.class);
        Path csv = dir.resolve("data.csv");
        Files.writeString(csv, "id,name\n1,Müller\n", StandardCharsets.UTF_8);
        assertThat(detector.check(csv, "csv")).isNotBlank();
    }

    @Test
    void rejectsUnknownExtensions() throws Exception {
        Path f = dir.resolve("x.exe");
        Files.writeString(f, "hello");
        assertThatThrownBy(() -> detector.check(f, "exe")).isInstanceOf(ContentTypeDetector.Mismatch.class);
    }
}
