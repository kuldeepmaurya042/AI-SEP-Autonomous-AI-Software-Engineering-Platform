package com.aisep.scm.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.scm.ZipFixtures;
import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;

/** FR-SCM-005, FR-SCM-006: what archive import accepts and refuses. */
class ArchiveImporterTest {

    @TempDir Path tmp;

    static ScmProperties props(int maxFiles, String maxSize) {
        return new ScmProperties("aisep/", List.of("main"), "AI-SEP", "bot@test", maxFiles, DataSize.parse(maxSize),
                DataSize.ofMegabytes(10), false, Duration.ofSeconds(30), DataSize.ofKilobytes(512), DataSize.ofMegabytes(1), 100);
    }

    private Repository bare() throws Exception {
        return Git.init().setBare(true).setDirectory(tmp.resolve("bare.git").toFile()).call().getRepository();
    }

    private static Map<String, String> tree(Repository repo, org.eclipse.jgit.lib.ObjectId treeId) throws IOException {
        Map<String, String> out = new HashMap<>();
        try (TreeWalk tw = new TreeWalk(repo)) {
            tw.addTree(treeId);
            tw.setRecursive(true);
            while (tw.next()) {
                FileMode m = tw.getFileMode(0);
                String kind = m.equals(FileMode.SYMLINK) ? "link:" : m.equals(FileMode.EXECUTABLE_FILE) ? "exec:" : "";
                out.put(tw.getPathString(), kind + new String(repo.open(tw.getObjectId(0)).getBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    @Test
    @Tag("FR-SCM-005")
    void sourceZipBecomesATreeWithModesAndInternalLinks() throws Exception {
        Path zip = new ZipFixtures().file("shop-main/README.md", "# Shop\n")
                .file("shop-main/bin/run.sh", "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8), 0100755)
                .symlink("shop-main/docs/readme-link", "../README.md")
                .file("shop-main/.git/config", "[core]\n").file("__MACOSX/shop-main/._README.md", "x")
                .write(tmp);
        try (Repository repo = bare()) {
            ArchiveImporter.ImportedTree t = new ArchiveImporter(props(100, "10MB")).zipToTree(zip, repo);
            assertThat(t.files()).isEqualTo(3);
            assertThat(tree(repo, t.treeId())).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "README.md", "# Shop\n",
                    "bin/run.sh", "exec:#!/bin/sh\necho hi\n",
                    "docs/readme-link", "link:../README.md"));
        }
    }

    @Test
    @Tag("FR-SCM-006")
    void hostileArchivesAreRefused() throws Exception {
        ArchiveImporter importer = new ArchiveImporter(props(3, "1KB"));
        try (Repository repo = bare()) {
            for (var c : List.of(
                    new Object[] {new ZipFixtures().file("../evil.sh", "x"), "UNSAFE_PATH"},
                    new Object[] {new ZipFixtures().file("/etc/passwd", "x"), "UNSAFE_PATH"},
                    new Object[] {new ZipFixtures().file("a/../../evil", "x"), "UNSAFE_PATH"},
                    new Object[] {new ZipFixtures().file("C:/windows/x", "x"), "UNSAFE_PATH"},
                    new Object[] {new ZipFixtures().file("ok.txt", "x").symlink("link", "../../etc/passwd"), "UNSAFE_SYMLINK"},
                    new Object[] {new ZipFixtures().symlink("link", "/etc/passwd"), "UNSAFE_SYMLINK"},
                    new Object[] {new ZipFixtures().file("a", "1").file("b", "2").file("c", "3").file("d", "4"), "TOO_MANY_FILES"},
                    new Object[] {new ZipFixtures().file("big", "x".repeat(2000)), "ARCHIVE_TOO_LARGE"},
                    new Object[] {new ZipFixtures().file("a.txt", "1").file("a.txt", "2"), "DUPLICATE_ENTRY"},
                    new Object[] {new ZipFixtures().file("x", "1").file("x/y", "2"), "PATH_CONFLICT"},
                    new Object[] {new ZipFixtures().file(".git/hooks/post-checkout", "x"), "EMPTY_ARCHIVE"})) {
                Path zip = ((ZipFixtures) c[0]).write(tmp);
                Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() -> importer.zipToTree(zip, repo));
                assertThat(thrown).as(c[1].toString())
                        .isInstanceOfSatisfying(ScmErrors.UnsafeContent.class, e -> assertThat(e.code()).isEqualTo(c[1]));
            }
            Path notZip = Files.writeString(tmp.resolve("not.zip"), "plain text");
            assertThatThrownBy(() -> importer.zipToTree(notZip, repo))
                    .isInstanceOfSatisfying(ScmErrors.UnsafeContent.class, e -> assertThat(e.code()).isEqualTo("INVALID_ARCHIVE"));
        }
    }

    @Test
    @Tag("FR-SCM-006")
    void zippedRepositoryIsExtractedWithoutLinks() throws Exception {
        Path src = tmp.resolve("src");
        try (Git git = Git.init().setDirectory(src.toFile()).setInitialBranch("main").call()) {
            Files.writeString(src.resolve("a.txt"), "a");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("first").setSign(false).setAuthor("t", "t@t").setCommitter("t", "t@t").call();
        }
        Path zip = Files.write(tmp.resolve("repo.zip"), ZipFixtures.ofFolder(src, "project/"));
        Path found = new ArchiveImporter(props(1000, "10MB")).extractRepository(zip, tmp.resolve("out"));
        assertThat(found).endsWith(Path.of("project", ".git"));
        assertThat(Files.isRegularFile(found.resolve("HEAD"))).isTrue();

        Path withLink = new ZipFixtures().file("r/.git/HEAD", "ref: refs/heads/main\n").symlink("r/.git/objects", "/etc").write(tmp);
        assertThatThrownBy(() -> new ArchiveImporter(props(1000, "10MB")).extractRepository(withLink, tmp.resolve("out2")))
                .isInstanceOfSatisfying(ScmErrors.UnsafeContent.class, e -> assertThat(e.code()).isEqualTo("UNSAFE_SYMLINK"));
        Path noRepo = new ZipFixtures().file("readme.txt", "x").write(tmp);
        assertThatThrownBy(() -> new ArchiveImporter(props(1000, "10MB")).extractRepository(noRepo, tmp.resolve("out3")))
                .isInstanceOfSatisfying(ScmErrors.UnsafeContent.class, e -> assertThat(e.code()).isEqualTo("NOT_A_REPOSITORY"));
    }
}
