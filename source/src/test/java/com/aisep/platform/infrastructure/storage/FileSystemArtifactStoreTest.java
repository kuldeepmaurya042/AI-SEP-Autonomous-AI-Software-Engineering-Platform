package com.aisep.platform.infrastructure.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.platform.api.StoredArtifact;
import com.aisep.shared.Errors;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("DATA-05")
@Tag("SEC-33")
class FileSystemArtifactStoreTest {

    @TempDir Path root;
    private FileSystemArtifactStore store;

    @BeforeEach
    void setUp() {
        store = new FileSystemArtifactStore(new StorageProperties(root));
    }

    private static InputStream text(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void storesContentWithHashAndSize() throws IOException {
        StoredArtifact stored = store.store("documents/p1/d1/v1/original", text("hello"), 100);

        assertThat(stored.relativePath()).isEqualTo("documents/p1/d1/v1/original");
        assertThat(stored.sizeBytes()).isEqualTo(5);
        assertThat(stored.sha256())
                .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
        try (InputStream in = store.open("documents/p1/d1/v1/original")) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
        }
    }

    @Test
    void refusesToOverwrite() {
        store.store("evidence/a.log", text("one"), 100);
        assertThatThrownBy(() -> store.store("evidence/a.log", text("two"), 100))
                .isInstanceOf(Errors.Conflict.class);
    }

    @Test
    void enforcesSizeLimitAndLeavesNothingBehind() throws IOException {
        assertThatThrownBy(() -> store.store("incoming/big.bin", text("0123456789"), 5))
                .isInstanceOf(Errors.PayloadTooLarge.class);
        assertThat(store.exists("incoming/big.bin")).isFalse();
        try (var files = Files.list(root.resolve("incoming"))) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void rejectsPathsThatEscapeTheRoot() {
        for (String bad :
                new String[] {"../outside", "/etc/passwd", "a/../../x", "a\\b", "", "a\0b", "."}) {
            assertThatThrownBy(() -> store.store(bad, text("x"), 10))
                    .as(bad)
                    .isInstanceOf(Errors.BadRequest.class);
        }
    }

    @Test
    void rejectsSymlinksPointingOutside(@TempDir Path outside) throws IOException {
        Files.createDirectories(root.resolve("workspaces"));
        Files.createSymbolicLink(root.resolve("workspaces/link"), outside);

        assertThatThrownBy(() -> store.store("workspaces/link/file", text("x"), 10))
                .isInstanceOf(Errors.BadRequest.class);
        assertThat(Files.list(outside)).isEmpty();
    }

    @Test
    void deletesOnlyInMutableAreas() {
        store.store("incoming/tmp.bin", text("x"), 10);
        store.store("evidence/run.log", text("x"), 10);

        store.deleteMutable("incoming/tmp.bin");
        assertThat(store.exists("incoming/tmp.bin")).isFalse();
        assertThatThrownBy(() -> store.deleteMutable("evidence/run.log"))
                .isInstanceOf(Errors.RuleViolation.class);
        assertThat(store.exists("evidence/run.log")).isTrue();
    }

    @Test
    void missingFilesAreReportedAsNotFound() {
        assertThatThrownBy(() -> store.open("documents/none")).isInstanceOf(Errors.NotFound.class);
        assertThatThrownBy(() -> store.size("documents/none")).isInstanceOf(Errors.NotFound.class);
    }
}
