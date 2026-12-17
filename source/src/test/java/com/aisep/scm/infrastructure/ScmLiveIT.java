package com.aisep.scm.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.aisep.project.api.RepositoryMode;
import com.aisep.scm.application.SourceControlProvider;
import com.aisep.scm.application.SourceControlProvider.Connection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live checks against GitHub and GitLab (FR-SCM-016). They run only when test credentials are set
 * in the environment; otherwise they are skipped and the integrations stay NOT_LIVE_VERIFIED.
 *
 * <ul>
 *   <li>{@code AISEP_TEST_GITHUB_PAT} (+ optional {@code AISEP_TEST_GITHUB_URL}, {@code AISEP_TEST_GITHUB_REPO})
 *   <li>{@code AISEP_TEST_GITLAB_TOKEN} (+ optional {@code AISEP_TEST_GITLAB_URL}, {@code AISEP_TEST_GITLAB_PROJECT})
 * </ul>
 * Read-only: they validate, list repositories and branches and clone; they never push.
 */
@Tag("FR-SCM-016")
class ScmLiveIT {

    private static final ScmProperties PROPS = new ScmProperties("aisep/", List.of("main"), "AI-SEP", "bot@test", 100_000,
            DataSize.ofGigabytes(2), DataSize.ofGigabytes(1), false, Duration.ofSeconds(120), DataSize.ofKilobytes(512),
            DataSize.ofMegabytes(1), 100);

    private static void exercise(SourceControlProvider provider, Connection c, String repoRef) throws Exception {
        provider.validateConnection(c);
        List<SourceControlProvider.RemoteRepository> repos = provider.listRepositories(c);
        assertThat(repos).isNotEmpty();
        if (repoRef != null && !repoRef.isBlank()) {
            SourceControlProvider.RemoteRepository repo = provider.repository(c, repoRef);
            assertThat(provider.listBranches(c, repo)).extracting(SourceControlProvider.BranchInfo::name).contains(repo.defaultBranch());
            Path dir = Files.createTempDirectory("live-clone-").resolve("wc");
            provider.cloneRepository(c, repo, dir);
            assertThat(Files.isDirectory(dir.resolve(".git"))).isTrue();
            ScmPaths.deleteTree(dir.getParent());
        }
    }

    @Test
    void gitHubPersonalAccessToken() throws Exception {
        String token = System.getenv("AISEP_TEST_GITHUB_PAT");
        assumeTrue(token != null && !token.isBlank(), "NOT_LIVE_VERIFIED: AISEP_TEST_GITHUB_PAT is not set");
        JsonMapper json = JsonMapper.builder().build();
        GitHubProvider gh = new GitHubProvider(PROPS, new ProviderHttp(json, PROPS), Clock.systemUTC());
        Connection c = gh.connect(new SourceControlProvider.ConnectionSettings(RepositoryMode.GITHUB,
                System.getenv("AISEP_TEST_GITHUB_URL"), "GITHUB_PAT", null, null, token));
        exercise(gh, c, System.getenv("AISEP_TEST_GITHUB_REPO"));
    }

    @Test
    void gitLabAccessToken() throws Exception {
        String token = System.getenv("AISEP_TEST_GITLAB_TOKEN");
        assumeTrue(token != null && !token.isBlank(), "NOT_LIVE_VERIFIED: AISEP_TEST_GITLAB_TOKEN is not set");
        JsonMapper json = JsonMapper.builder().build();
        GitLabProvider gl = new GitLabProvider(PROPS, new ProviderHttp(json, PROPS));
        Connection c = gl.connect(new SourceControlProvider.ConnectionSettings(RepositoryMode.GITLAB,
                System.getenv("AISEP_TEST_GITLAB_URL"), "GITLAB_TOKEN", null, null, token));
        exercise(gl, c, System.getenv("AISEP_TEST_GITLAB_PROJECT"));
    }
}
