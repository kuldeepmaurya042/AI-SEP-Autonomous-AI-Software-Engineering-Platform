package com.aisep.scm.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class ScmDomainTest {

    @Test
    @Tag("FR-SCM-010")
    void branchRules() {
        BranchRules r = new BranchRules("aisep/", List.of("main", "master", "release/*"));
        assertThat(r.isFeatureBranch("aisep/login")).isTrue();
        assertThat(r.isFeatureBranch("aisep/")).isFalse();
        assertThat(r.isFeatureBranch("feature/login")).isFalse();
        assertThat(r.isProtected("main", "develop")).isTrue();
        assertThat(r.isProtected("develop", "develop")).as("default branch").isTrue();
        assertThat(r.isProtected("release/1.0", "main")).isTrue();
        assertThat(r.isProtected("aisep/x", "main")).isFalse();
        assertThat(r.featureBranchFor("Add login & sign-up!")).isEqualTo("aisep/add-login-sign-up");
        for (String bad : List.of("", "a..b", "/a", "a/", "-x", "a.lock", "a b", "HEAD", "x/.y", "a//b", "a~1", "a:b")) {
            assertThatThrownBy(() -> BranchRules.requireValid(bad)).as(bad).isInstanceOf(ScmErrors.UnsafeContent.class);
        }
        assertThat(BranchRules.requireValid(" aisep/fix-1.2 ")).isEqualTo("aisep/fix-1.2");
    }

    @Test
    @Tag("FR-SCM-014")
    void commitTrailersAreSetByThePlatformOnly() {
        UUID u = UUID.randomUUID();
        UUID p = UUID.randomUUID();
        UUID j = UUID.randomUUID();
        String m = CommitMessages.withTrailers("Add login\n\nAI-SEP-User: forged\nai-sep-job: forged", u, p, j);
        assertThat(m).isEqualTo("Add login\n\nAI-SEP-User: " + u + "\nAI-SEP-Project: " + p + "\nAI-SEP-Job: " + j + "\n");
        assertThat(CommitMessages.withTrailers("x", u, p, null)).doesNotContain("AI-SEP-Job");
        assertThatThrownBy(() -> CommitMessages.withTrailers("  ", u, p, null)).isInstanceOf(ScmErrors.UnsafeContent.class);
        assertThatThrownBy(() -> CommitMessages.withTrailers("AI-SEP-User: x", u, p, null)).isInstanceOf(ScmErrors.UnsafeContent.class);
    }

    @Test
    @Tag("FR-SCM-006")
    void safePaths() {
        assertThat(SafePaths.normalize("a/./b//c")).isEqualTo("a/b/c");
        assertThat(SafePaths.normalizeOrRoot("/")).isEmpty();
        assertThat(SafePaths.symlinkStaysInside("docs/link", "../README.md")).isTrue();
        assertThat(SafePaths.symlinkStaysInside("docs/link", "../../x")).isFalse();
        assertThat(SafePaths.symlinkStaysInside("link", "/etc")).isFalse();
        assertThat(SafePaths.isGitInternal("a/.git/config")).isTrue();
        assertThat(SafePaths.isGitInternal("a/.gitignore")).isFalse();
    }
}
