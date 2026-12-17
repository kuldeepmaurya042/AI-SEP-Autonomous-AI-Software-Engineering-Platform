package com.aisep.execution.infrastructure;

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

/** {@code sandbox_images}, {@code sandbox_runs}, {@code run_evidence}. */
@Repository
public class JdbcExecutionStore {

    public record ImageRow(UUID id, String name, String reference, String digest, String purpose, String description,
            boolean active, @Nullable UUID registeredBy, Instant registeredAt) {}

    public record RunRow(UUID id, UUID projectId, @Nullable UUID jobId, String kind, UUID imageId, String commandsJson,
            String sourceAccess, String network, @Nullable UUID requestedBy, String status, @Nullable String outcome,
            @Nullable Integer exitCode, @Nullable Instant startedAt, @Nullable Instant finishedAt, @Nullable Long durationMs,
            @Nullable Long peakMemoryBytes, @Nullable String detail, Instant createdAt, String purpose,
            @Nullable UUID agentSessionId, @Nullable String commitSha) {}

    public record EvidenceRow(UUID runId, String kind, String name, String storagePath, String sha256, long sizeBytes,
            Instant createdAt) {}

    private final JdbcClient jdbc;

    JdbcExecutionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // Images ---------------------------------------------------------------------------------------

    public void insertImage(ImageRow r) {
        jdbc.sql("""
                        INSERT INTO sandbox_images (id, name, reference, digest, purpose, description, active, registered_by, registered_at)
                        VALUES (:id, :n, :r, :d, :p, :desc, :a, :by, :at)
                        """)
                .param("id", r.id()).param("n", r.name()).param("r", r.reference()).param("d", r.digest())
                .param("p", r.purpose()).param("desc", r.description()).param("a", r.active())
                .param("by", r.registeredBy()).param("at", Timestamp.from(r.registeredAt())).update();
    }

    public List<ImageRow> images() {
        return jdbc.sql("SELECT * FROM sandbox_images ORDER BY name").query((rs, n) -> image(rs)).list();
    }

    public Optional<ImageRow> imageByName(String name) {
        return jdbc.sql("SELECT * FROM sandbox_images WHERE name = :n").param("n", name).query((rs, n) -> image(rs)).optional();
    }

    public Optional<ImageRow> image(UUID id) {
        return jdbc.sql("SELECT * FROM sandbox_images WHERE id = :id").param("id", id).query((rs, n) -> image(rs)).optional();
    }

    public Optional<ImageRow> activeByPurpose(String purpose) {
        return jdbc.sql("SELECT * FROM sandbox_images WHERE purpose = :p AND active ORDER BY registered_at DESC LIMIT 1")
                .param("p", purpose).query((rs, n) -> image(rs)).optional();
    }

    public void setImageActive(UUID id, boolean active) {
        jdbc.sql("UPDATE sandbox_images SET active = :a WHERE id = :id").param("a", active).param("id", id).update();
    }

    // Runs -----------------------------------------------------------------------------------------

    public void insertRun(UUID id, UUID projectId, String kind, UUID imageId, String commandsJson, String access,
            String network, @Nullable UUID requestedBy, Instant at) {
        insertRun(id, projectId, kind, imageId, commandsJson, access, network, requestedBy, at, "MANUAL", null);
    }

    public void insertRun(UUID id, UUID projectId, String kind, UUID imageId, String commandsJson, String access,
            String network, @Nullable UUID requestedBy, Instant at, String purpose, @Nullable UUID agentSessionId) {
        jdbc.sql("""
                        INSERT INTO sandbox_runs (id, project_id, kind, image_id, commands, source_access, network, requested_by,
                            status, created_at, purpose, agent_session_id, correlation_id)
                        VALUES (:id, :p, :k, :i, CAST(:c AS JSONB), :sa, :nw, :by, 'PENDING', :at, :purpose, :session, :cid)
                        """)
                .param("id", id).param("p", projectId).param("k", kind).param("i", imageId).param("c", commandsJson)
                .param("sa", access).param("nw", network).param("by", requestedBy).param("at", Timestamp.from(at))
                .param("purpose", purpose).param("session", agentSessionId)
                .param("cid", com.aisep.shared.Correlation.current()).update();
    }

    public void appendDetail(UUID runId, String text) {
        jdbc.sql("UPDATE sandbox_runs SET detail = COALESCE(detail, '') || :t WHERE id = :id").param("t", text).param("id", runId)
                .update();
    }

    public void setCommit(UUID runId, String commitSha) {
        jdbc.sql("UPDATE sandbox_runs SET commit_sha = :c WHERE id = :id").param("c", commitSha).param("id", runId).update();
    }

    public Optional<RunRow> runByJob(UUID jobId) {
        return jdbc.sql("SELECT * FROM sandbox_runs WHERE job_id = :j").param("j", jobId).query((rs, n) -> run(rs)).optional();
    }

    public void attachJob(UUID runId, UUID jobId) {
        jdbc.sql("UPDATE sandbox_runs SET job_id = :j WHERE id = :id").param("j", jobId).param("id", runId).update();
    }

    public void markRunning(UUID runId, Instant at) {
        jdbc.sql("UPDATE sandbox_runs SET status = 'RUNNING', started_at = :at WHERE id = :id AND status <> 'FINISHED'")
                .param("at", Timestamp.from(at)).param("id", runId).update();
    }

    public void finish(UUID runId, String outcome, @Nullable Integer exitCode, Instant at, long durationMs,
            @Nullable Long peakMemory, String detail) {
        jdbc.sql("""
                        UPDATE sandbox_runs SET status = 'FINISHED', outcome = :o, exit_code = :e, finished_at = :at,
                            duration_ms = :d, peak_memory_bytes = :m, detail = :detail WHERE id = :id
                        """)
                .param("o", outcome).param("e", exitCode).param("at", Timestamp.from(at)).param("d", durationMs)
                .param("m", peakMemory).param("detail", detail).param("id", runId).update();
    }

    public Optional<RunRow> run(UUID id) {
        return jdbc.sql("SELECT * FROM sandbox_runs WHERE id = :id").param("id", id).query((rs, n) -> run(rs)).optional();
    }

    public List<RunRow> runs(UUID projectId, int limit) {
        return jdbc.sql("SELECT * FROM sandbox_runs WHERE project_id = :p ORDER BY created_at DESC LIMIT :l")
                .param("p", projectId).param("l", limit).query((rs, n) -> run(rs)).list();
    }

    public Optional<UUID> projectOfRun(UUID id) {
        return jdbc.sql("SELECT project_id FROM sandbox_runs WHERE id = :id").param("id", id).query(UUID.class).optional();
    }

    // Evidence -------------------------------------------------------------------------------------

    public void insertEvidence(EvidenceRow e) {
        jdbc.sql("""
                        INSERT INTO run_evidence (run_id, kind, name, storage_path, sha256, size_bytes, created_at)
                        VALUES (:r, :k, :n, :p, :s, :z, :at)
                        """)
                .param("r", e.runId()).param("k", e.kind()).param("n", e.name()).param("p", e.storagePath())
                .param("s", e.sha256()).param("z", e.sizeBytes()).param("at", Timestamp.from(e.createdAt())).update();
    }

    public List<EvidenceRow> evidence(UUID runId) {
        return jdbc.sql("SELECT * FROM run_evidence WHERE run_id = :r ORDER BY kind, name").param("r", runId)
                .query((rs, n) -> new EvidenceRow(rs.getObject("run_id", UUID.class), rs.getString("kind"), rs.getString("name"),
                        rs.getString("storage_path"), rs.getString("sha256"), rs.getLong("size_bytes"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    private static ImageRow image(ResultSet rs) throws SQLException {
        return new ImageRow(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("reference"),
                rs.getString("digest"), rs.getString("purpose"), rs.getString("description"), rs.getBoolean("active"),
                rs.getObject("registered_by", UUID.class), rs.getTimestamp("registered_at").toInstant());
    }

    private static RunRow run(ResultSet rs) throws SQLException {
        return new RunRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("job_id", UUID.class), rs.getString("kind"), rs.getObject("image_id", UUID.class),
                rs.getString("commands"), rs.getString("source_access"), rs.getString("network"),
                rs.getObject("requested_by", UUID.class), rs.getString("status"), rs.getString("outcome"),
                (Integer) rs.getObject("exit_code"), ts(rs, "started_at"), ts(rs, "finished_at"),
                (Long) rs.getObject("duration_ms"), (Long) rs.getObject("peak_memory_bytes"), rs.getString("detail"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("purpose"), rs.getObject("agent_session_id", UUID.class),
                rs.getString("commit_sha"));
    }

    private static @Nullable Instant ts(ResultSet rs, String c) throws SQLException {
        Timestamp t = rs.getTimestamp(c);
        return t == null ? null : t.toInstant();
    }
}
