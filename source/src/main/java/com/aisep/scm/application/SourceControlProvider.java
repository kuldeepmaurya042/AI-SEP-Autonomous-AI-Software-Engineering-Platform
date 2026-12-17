package com.aisep.scm.application;

import com.aisep.project.api.RepositoryMode;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.eclipse.jgit.lib.PersonIdent;
import org.jspecify.annotations.Nullable;

/**
 * One kind of repository host (FR-SCM-001; SDD 8.1). REST calls differ per provider; Git
 * transport, branches, commits and history use JGit in every adapter, with the credential held
 * in memory for the duration of one call (FR-SCM-008, ADR-09).
 */
public interface SourceControlProvider {

    /** What a project owner configures. {@code secret} is a token or a GitHub App private key. */
    record ConnectionSettings(RepositoryMode mode, @Nullable String baseUrl, String authType, @Nullable String appId,
            @Nullable String installationId, @Nullable String secret) {

        @Override
        public String toString() {
            return "ConnectionSettings[" + mode + ", " + baseUrl + ", " + authType + "]";
        }
    }

    /** A usable connection: settings plus the derived API endpoint. Never serialised. */
    record Connection(ConnectionSettings settings, String baseUrl, String apiUrl) {

        @Override
        public String toString() {
            return "Connection[" + settings.mode() + ", " + baseUrl + "]";
        }
    }

    record RemoteRepository(String ref, String name, String cloneUrl, @Nullable String webUrl, String defaultBranch) {}

    record BranchInfo(String name, String sha, boolean protectedBranch) {}

    record CommitInfo(String sha, String subject, String message, String authorName, String authorEmail, Instant time) {}

    record PullRequestSpec(String title, String body, String sourceBranch, String targetBranch) {}

    record PullRequestInfo(long number, String url, String state) {}

    /** How a push ended. {@code rejected} carries the provider's reason when the remote refused it. */
    record PushOutcome(boolean ok, String status, String sha, @Nullable String rejected) {}

    RepositoryMode mode();

    /** Checks and completes the settings (URLs, required fields) without calling the provider. */
    Connection connect(ConnectionSettings settings);

    /** Calls the provider to prove the credential works; throws when it does not. */
    void validateConnection(Connection connection);

    /** Repositories the credential can reach (FR-SCM-007). */
    List<RemoteRepository> listRepositories(Connection connection);

    RemoteRepository repository(Connection connection, String ref);

    List<BranchInfo> listBranches(Connection connection, RemoteRepository repository);

    /** Clones into {@code workdir} (which must not exist), checking out the default branch. */
    void cloneRepository(Connection connection, RemoteRepository repository, Path workdir);

    /** Updates the remote-tracking branches of the working copy. */
    void fetch(Connection connection, RemoteRepository repository, Path workdir);

    /** Creates {@code name} at {@code from} (a branch or commit) in the working copy and checks it out. */
    void createBranch(Path workdir, String name, @Nullable String from);

    /** Stages every change in the working copy and commits it on the checked-out branch. */
    CommitInfo commitChanges(Path workdir, String message, PersonIdent identity);

    PushOutcome pushChanges(Connection connection, RemoteRepository repository, Path workdir, String branch, boolean force);

    PullRequestInfo createPullRequest(Connection connection, RemoteRepository repository, PullRequestSpec spec);

    List<CommitInfo> getCommitHistory(Path workdir, String ref, int limit);

    /** Deletes a branch on the remote (the caller holds the destructive authorization). */
    void deleteBranch(Connection connection, RemoteRepository repository, Path workdir, String branch);
}
