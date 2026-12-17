package com.aisep.scm.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.scm.domain.ScmErrors;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SDD 8.3: file tools stay inside the working copy, skip .git, refuse links and respect size limits. */
class WorkspaceFileSystemTest {

    @TempDir Path root;
    @TempDir Path outside;

    private static void code(Runnable r, String code) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(ScmErrors.UnsafeContent.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    @Tag("FR-SCM-006")
    void pathsCannotEscapeOrFollowLinks() throws Exception {
        Files.createDirectories(root.resolve(".git"));
        Files.writeString(root.resolve(".git/config"), "secret");
        Files.writeString(outside.resolve("passwd"), "root:x");
        Files.createSymbolicLink(root.resolve("link"), outside);
        Files.createSymbolicLink(root.resolve("file-link"), outside.resolve("passwd"));
        WorkspaceFileSystem fs = new WorkspaceFileSystem(root, 1000, 1000);
        code(() -> fs.read("../" + outside.getFileName() + "/passwd", 1, null), "UNSAFE_PATH");
        code(() -> fs.read("/etc/passwd", 1, null), "UNSAFE_PATH");
        code(() -> fs.read(".git/config", 1, null), "UNSAFE_PATH");
        code(() -> fs.read("src/.git/config", 1, null), "UNSAFE_PATH");
        code(() -> fs.read("link/passwd", 1, null), "UNSAFE_PATH");
        code(() -> fs.read("file-link", 1, null), "UNSAFE_PATH");
        code(() -> fs.write("link/new.txt", "x"), "UNSAFE_PATH");
        code(() -> fs.write("../x.txt", "x"), "UNSAFE_PATH");
        assertThat(Files.exists(outside.resolve("new.txt"))).isFalse();
        assertThat(fs.list("", true, 100)).extracting(WorkspaceFileSystem.Entry::path).doesNotContain(".git", ".git/config");
    }

    @Test
    void readWriteEditSearchAndDelete() throws Exception {
        WorkspaceFileSystem fs = new WorkspaceFileSystem(root, 100, 200);
        fs.write("src/App.java", "class App {\n  int x = 1;\n}\n");
        assertThat(fs.read("src/App.java", 2, 2).content()).isEqualTo("  int x = 1;\n");
        assertThat(fs.read("src/App.java", 1, null).totalLines()).isEqualTo(3);
        fs.edit("src/App.java", "x = 1", "x = 2");
        assertThat(fs.readAll("src/App.java")).contains("x = 2");
        code(() -> fs.edit("src/App.java", "missing", "y"), "EDIT_NOT_FOUND");
        fs.write("src/Twice.java", "a a");
        code(() -> fs.edit("src/Twice.java", "a", "b"), "EDIT_AMBIGUOUS");
        assertThat(fs.search("x = 2", false, "", 10)).singleElement()
                .satisfies(m -> assertThat(m.path() + ":" + m.line()).isEqualTo("src/App.java:2"));
        assertThat(fs.search("cl.ss", true, "src", 10)).hasSize(1);
        code(() -> fs.search("(", true, "", 10), "INVALID_QUERY");
        code(() -> fs.write("big.txt", "x".repeat(201)), "FILE_TOO_LARGE");
        Files.write(root.resolve("bin.dat"), new byte[] {1, 0, 2});
        code(() -> fs.read("bin.dat", 1, null), "BINARY_FILE");
        Files.writeString(root.resolve("large.txt"), "y".repeat(150));
        code(() -> fs.read("large.txt", 1, null), "FILE_TOO_LARGE");
        fs.delete("src/Twice.java");
        assertThat(Files.exists(root.resolve("src/Twice.java"))).isFalse();
        code(() -> fs.delete("src/Twice.java"), "NOT_FOUND_FILE");
        code(() -> fs.list("src/App.java", false, 10), "NOT_A_FOLDER");
    }
}
