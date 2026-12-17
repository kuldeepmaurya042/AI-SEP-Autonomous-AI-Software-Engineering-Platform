package com.aisep.scm.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Tables of the source control module (migration V202611061000). */
@Repository
public class JdbcScmStore {

    /**
     * The project's repository link. {@code credentialSealed} is never mapped to a response.
     */
    public record RepositoryRow(UUID projectId, String provider, @Nullable String baseUrl, String authType,
            @Nullable String appId, @Nullable String installationId, @Nullable String credentialSealed,
            @Nullable String credentialHint, String connectionStatus, @Nullable String connectionError,
            @Nullable Instant validatedAt, @Nullable String repoRef, @Nullable String repoName, @Nullable String cloneUrl,
            @Nullable String webUrl, @Nullable String defaultBranch, String syncStatus, @Nullable String syncError,
            @Nullable Instant syncedAt, @Nullable String headSha, UUID createdBy, Instant createdAt, Instant updatedAt,
            long version) {

        @Override
        public String toString() {
            return "RepositoryRow[project=" + projectId + ", provider=" + provider + ", repo=" + repoRef + "]";
        }
    }

    public record PullRequestRow(UUID id, UUID projectId, String provider, long number, String url, String title,
            String sourceBranch, String targetBranch, String headSha, UUID createdBy, @Nullable UUID agentSessionId,
            Instant createdAt) {}

    public record OperationRow(UUID id, UUID projectId, UUID userId, @Nullable UUID jobId, String operation,
            @Nullable String branch, @Nullable String commitSha, String result, String detail, Instant createdAt) {}

    private final JdbcClient jdbc;

    JdbcScmStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static RepositoryRow repository(ResultSet rs, int n) throws SQLException {
        return new RepositoryRow(rs.getObject("project_id", UUID.class), rs.getString("provider"), rs.getString("base_url"),
                rs.getString("auth_type"), rs.getString("app_id"), rs.getString("installation_id"),
                rs.getString("credential_sealed"), rs.getString("credential_hint"), rs.getString("connection_status"),
                rs.getString("connection_error"), instant(rs, "validated_at"), rs.getString("repo_ref"),
                rs.getString("repo_name"), rs.getString("clone_url"), rs.getString("web_url"), rs.getString("default_branch"),
                rs.getString("sync_status"), rs.getString("sync_error"), instant(rs, "synced_at"), rs.getString("head_sha"),
                rs.getObject("created_by", UUID.class), instant(rs, "created_at"), instant(rs, "updated_at"),
                rs.getLong("version"));
    }

    public Optional<RepositoryRow> repository(UUID projectId) {
        return jdbc.sql("SELECT * FROM scm_repositories WHERE project_id = :p").param("p", projectId)
                .query(JdbcScmStore::repository).optional();
    }

    public Optional<RepositoryRow> lock(UUID projectId) {
        return jdbc.sql("SELECT * FROM scm_repositories WHERE project_id = :p FOR UPDATE").param("p", projectId)
                .query(JdbcScmStore::repository).optional();
    }

    /** Creates or replaces the connection settings; the repository choice and sync state are reset. */
    public void saveConnection(UUID projectId, String provider, @Nullable String baseUrl, String authType,
            @Nullable String appId, @Nullable String installationId, @Nullable String credentialSealed,
            @Nullable String credentialHint, String status, @Nullable String error, @Nullable Instant validatedAt,
            UUID actor, Instant now) {
        jdbc.sql("""
                        INSERT INTO scm_repositories (project_id, provider, base_url, auth_type, app_id, installation_id,
                            credential_sealed, credential_hint, connection_status, connection_error, validated_at,
                            sync_status, created_by, created_at, updated_at)
                        VALUES (:p, :provider, :base, :auth, :app, :inst, :cred, :hint, :status, :error, :validated,
                            'NOT_SYNCED', :actor, :now, :now)
                        ON CONFLICT (project_id) DO UPDATE SET provider = :provider, base_url = :base, auth_type = :auth,
                            app_id = :app, installation_id = :inst, credential_sealed = :cred, credential_hint = :hint,
                            connection_status = :status, connection_error = :error, validated_at = :validated,
                            repo_ref = NULL, repo_name = NULL, clone_url = NULL, web_url = NULL, default_branch = NULL,
                            sync_status = 'NOT_SYNCED', sync_error = NULL, synced_at = NULL, head_sha = NULL,
                            updated_at = :now, version = scm_repositories.version + 1
                        """)
                .param("p", projectId).param("provider", provider).param("base", baseUrl).param("auth", authType)
                .param("app", appId).param("inst", installationId).param("cred", credentialSealed)
                .param("hint", credentialHint).param("status", status).param("error", error)
                .param("validated", ts(validatedAt)).param("actor", actor).param("now", ts(now)).update();
    }

    public void setConnectionStatus(UUID projectId, String status, @Nullable String error, Instant now) {
        jdbc.sql("""
                        UPDATE scm_repositories SET connection_status = :s, connection_error = :e, validated_at = :now,
                            updated_at = :now, version = version + 1 WHERE project_id = :p
                        """)
                .param("p", projectId).param("s", status).param("e", error).param("now", ts(now)).update();
    }

    public void linkRepository(UUID projectId, String repoRef, String repoName, String cloneUrl, @Nullable String webUrl,
            String defaultBranch, Instant now) {
        jdbc.sql("""
                        UPDATE scm_repositories SET repo_ref = :ref, repo_name = :name, clone_url = :clone, web_url = :web,
                            default_branch = :branch, sync_status = 'NOT_SYNCED', sync_error = NULL, synced_at = NULL,
                            head_sha = NULL, updated_at = :now, version = version + 1 WHERE project_id = :p
                        """)
                .param("p", projectId).param("ref", repoRef).param("name", repoName).param("clone", cloneUrl)
                .param("web", webUrl).param("branch", defaultBranch).param("now", ts(now)).update();
    }

    public void setDefaultBranch(UUID projectId, String branch, Instant now) {
        jdbc.sql("UPDATE scm_repositories SET default_branch = :b, updated_at = :now WHERE project_id = :p")
                .param("p", projectId).param("b", branch).param("now", ts(now)).update();
    }

    public void setSync(UUID projectId, String status, @Nullable String error, @Nullable String headSha, Instant now) {
        jdbc.sql("""
                        UPDATE scm_repositories SET sync_status = :s, sync_error = :e,
                            synced_at = CASE WHEN :s = 'READY' THEN CAST(:now AS TIMESTAMPTZ) ELSE synced_at END,
                            head_sha = COALESCE(:sha, head_sha), updated_at = :now WHERE project_id = :p
                        """)
                .param("p", projectId).param("s", status).param("e", error).param("sha", headSha).param("now", ts(now))
                .update();
    }

    public void insertPullRequest(PullRequestRow r) {
        jdbc.sql("""
                        INSERT INTO scm_pull_requests (id, project_id, provider, number, url, title, source_branch,
                            target_branch, head_sha, created_by, agent_session_id, created_at)
                        VALUES (:id, :p, :provider, :number, :url, :title, :source, :target, :sha, :by, :session, :at)
                        """)
                .param("id", r.id()).param("p", r.projectId()).param("provider", r.provider()).param("number", r.number())
                .param("url", r.url()).param("title", r.title()).param("source", r.sourceBranch())
                .param("target", r.targetBranch()).param("sha", r.headSha()).param("by", r.createdBy())
                .param("session", r.agentSessionId()).param("at", ts(r.createdAt())).update();
    }

    public List<PullRequestRow> pullRequests(UUID projectId) {
        return jdbc.sql("SELECT * FROM scm_pull_requests WHERE project_id = :p ORDER BY created_at DESC LIMIT 200")
                .param("p", projectId)
                .query((rs, n) -> new PullRequestRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getString("provider"), rs.getLong("number"), rs.getString("url"), rs.getString("title"),
                        rs.getString("source_branch"), rs.getString("target_branch"), rs.getString("head_sha"),
                        rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                        instant(rs, "created_at")))
                .list();
    }

    public void insertOperation(OperationRow r) {
        jdbc.sql("""
                        INSERT INTO scm_operations (id, project_id, user_id, job_id, operation, branch, commit_sha, result,
                            detail, created_at)
                        VALUES (:id, :p, :u, :job, :op, :branch, :sha, :result, :detail, :at)
                        """)
                .param("id", r.id()).param("p", r.projectId()).param("u", r.userId()).param("job", r.jobId())
                .param("op", r.operation()).param("branch", r.branch()).param("sha", r.commitSha())
                .param("result", r.result()).param("detail", r.detail()).param("at", ts(r.createdAt())).update();
    }

    public List<OperationRow> operations(UUID projectId, int limit) {
        return jdbc.sql("SELECT * FROM scm_operations WHERE project_id = :p ORDER BY created_at DESC LIMIT :l")
                .param("p", projectId).param("l", limit)
                .query((rs, n) -> new OperationRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getObject("user_id", UUID.class), rs.getObject("job_id", UUID.class), rs.getString("operation"),
                        rs.getString("branch"), rs.getString("commit_sha"), rs.getString("result"), rs.getString("detail"),
                        instant(rs, "created_at")))
                .list();
    }
}
