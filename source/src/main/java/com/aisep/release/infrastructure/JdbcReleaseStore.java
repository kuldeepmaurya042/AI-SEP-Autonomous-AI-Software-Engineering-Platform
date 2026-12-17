package com.aisep.release.infrastructure;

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

/** Persistence of criterion results, stage statuses, deviations, deployment verifications and releases. */
@Repository
public class JdbcReleaseStore {

    public record CriterionRow(String criterion, boolean met, String detail, String evidenceJson, @Nullable String commitSha,
            Instant evaluatedAt) {}

    public record StageRow(String status, boolean met, String reasonsJson, @Nullable Instant metSince, Instant evaluatedAt) {}

    public record DeviationRow(UUID id, UUID projectId, String requirementKey, String reason, UUID recordedBy, Instant createdAt,
            @Nullable UUID withdrawnBy, @Nullable Instant withdrawnAt) {}

    public record VerificationRow(UUID id, UUID projectId, UUID runId, String commitSha, UUID guideVersionId,
            @Nullable String environment, String commandsJson, UUID requestedBy, Instant createdAt) {}

    public record ReleaseRow(UUID id, UUID projectId, int releaseNo, String releaseKey, String versionLabel, String commitSha,
            String status, @Nullable String manifestJson, @Nullable String manifestSha256, @Nullable String packagePath,
            @Nullable String packageSha256, @Nullable Long packageSize, String detail, @Nullable UUID approvalId,
            @Nullable UUID jobId, @Nullable UUID createdBy, Instant createdAt, @Nullable Instant releasedAt,
            @Nullable Instant supersededAt) {}

    public record ArtifactRow(UUID id, UUID releaseId, String kind, String name, String storagePath, String sha256, long sizeBytes,
            Instant createdAt) {}

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private final JdbcClient jdbc;

    JdbcReleaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Serializes evaluations of one project. */
    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "release:" + projectId).query().singleRow();
    }

    // --- criteria and stages

    public void saveCriterion(UUID projectId, String criterion, boolean met, String detail, String evidenceJson,
            @Nullable String commitSha, Instant at) {
        jdbc.sql("""
                        INSERT INTO release_criteria (project_id, criterion, met, detail, evidence, commit_sha, evaluated_at)
                        VALUES (:p, :c, :m, :d, :e::jsonb, :sha, :at)
                        ON CONFLICT (project_id, criterion) DO UPDATE SET met = EXCLUDED.met, detail = EXCLUDED.detail,
                               evidence = EXCLUDED.evidence, commit_sha = EXCLUDED.commit_sha, evaluated_at = EXCLUDED.evaluated_at""")
                .param("p", projectId).param("c", criterion).param("m", met).param("d", detail).param("e", evidenceJson)
                .param("sha", commitSha).param("at", ts(at)).update();
    }

    public List<CriterionRow> criteria(UUID projectId) {
        return jdbc.sql("""
                        SELECT criterion, met, detail, evidence::text AS evidence, commit_sha, evaluated_at FROM release_criteria
                         WHERE project_id = :p ORDER BY criterion""")
                .param("p", projectId).query((rs, n) -> new CriterionRow(rs.getString("criterion"), rs.getBoolean("met"),
                        rs.getString("detail"), rs.getString("evidence"), rs.getString("commit_sha"),
                        rs.getTimestamp("evaluated_at").toInstant()))
                .list();
    }

    public Optional<StageRow> stage(UUID projectId, String status) {
        return stages(projectId).stream().filter(s -> s.status().equals(status)).findFirst();
    }

    /** Saves a stage status; {@code met_since} keeps the time it was first met in its current run of being met. */
    public void saveStage(UUID projectId, String status, boolean met, String reasonsJson, Instant at) {
        jdbc.sql("""
                        INSERT INTO project_stage_status (project_id, status, met, reasons, met_since, evaluated_at)
                        VALUES (:p, :s, :m, :r::jsonb, CASE WHEN :m THEN CAST(:at AS timestamptz) END, :at)
                        ON CONFLICT (project_id, status) DO UPDATE SET met = EXCLUDED.met, reasons = EXCLUDED.reasons,
                               met_since = CASE WHEN NOT EXCLUDED.met THEN NULL
                                                WHEN project_stage_status.met THEN project_stage_status.met_since
                                                ELSE EXCLUDED.met_since END,
                               evaluated_at = EXCLUDED.evaluated_at""")
                .param("p", projectId).param("s", status).param("m", met).param("r", reasonsJson).param("at", ts(at)).update();
    }

    public List<StageRow> stages(UUID projectId) {
        return jdbc.sql("""
                        SELECT status, met, reasons::text AS reasons, met_since, evaluated_at FROM project_stage_status
                         WHERE project_id = :p""")
                .param("p", projectId).query((rs, n) -> new StageRow(rs.getString("status"), rs.getBoolean("met"),
                        rs.getString("reasons"), instant(rs, "met_since"), rs.getTimestamp("evaluated_at").toInstant()))
                .list();
    }

    // --- deviations

    public boolean insertDeviation(DeviationRow d) {
        return jdbc.sql("""
                        INSERT INTO release_deviations (id, project_id, requirement_key, reason, recorded_by, created_at)
                        VALUES (:id, :p, :k, :r, :by, :at)
                        ON CONFLICT (project_id, requirement_key) WHERE withdrawn_at IS NULL DO NOTHING""")
                .param("id", d.id()).param("p", d.projectId()).param("k", d.requirementKey()).param("r", d.reason())
                .param("by", d.recordedBy()).param("at", ts(d.createdAt())).update() == 1;
    }

    public int withdrawDeviation(UUID id, UUID by, Instant at) {
        return jdbc.sql("UPDATE release_deviations SET withdrawn_by = :by, withdrawn_at = :at WHERE id = :id AND withdrawn_at IS NULL")
                .param("by", by).param("at", ts(at)).param("id", id).update();
    }

    public Optional<DeviationRow> deviation(UUID id) {
        return jdbc.sql("SELECT * FROM release_deviations WHERE id = :id").param("id", id).query(JdbcReleaseStore::deviation)
                .optional();
    }

    public List<DeviationRow> deviations(UUID projectId) {
        return jdbc.sql("SELECT * FROM release_deviations WHERE project_id = :p ORDER BY created_at").param("p", projectId)
                .query(JdbcReleaseStore::deviation).list();
    }

    private static DeviationRow deviation(ResultSet rs, int n) throws SQLException {
        return new DeviationRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("requirement_key"), rs.getString("reason"), rs.getObject("recorded_by", UUID.class),
                rs.getTimestamp("created_at").toInstant(), rs.getObject("withdrawn_by", UUID.class), instant(rs, "withdrawn_at"));
    }

    // --- deployment verifications

    public void insertVerification(VerificationRow v) {
        jdbc.sql("""
                        INSERT INTO deployment_verifications (id, project_id, run_id, commit_sha, guide_version_id, environment,
                               commands, requested_by, created_at)
                        VALUES (:id, :p, :r, :c, :g, :e, :cmd::jsonb, :by, :at)""")
                .param("id", v.id()).param("p", v.projectId()).param("r", v.runId()).param("c", v.commitSha())
                .param("g", v.guideVersionId()).param("e", v.environment()).param("cmd", v.commandsJson())
                .param("by", v.requestedBy()).param("at", ts(v.createdAt())).update();
    }

    public List<VerificationRow> verifications(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, project_id, run_id, commit_sha, guide_version_id, environment, commands::text AS commands,
                               requested_by, created_at
                          FROM deployment_verifications WHERE project_id = :p ORDER BY created_at DESC""")
                .param("p", projectId).query(JdbcReleaseStore::verification).list();
    }

    public Optional<VerificationRow> verificationByRun(UUID runId) {
        return jdbc.sql("""
                        SELECT id, project_id, run_id, commit_sha, guide_version_id, environment, commands::text AS commands,
                               requested_by, created_at
                          FROM deployment_verifications WHERE run_id = :r""")
                .param("r", runId).query(JdbcReleaseStore::verification).optional();
    }

    private static VerificationRow verification(ResultSet rs, int n) throws SQLException {
        return new VerificationRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("run_id", UUID.class), rs.getString("commit_sha"), rs.getObject("guide_version_id", UUID.class),
                rs.getString("environment"), rs.getString("commands"), rs.getObject("requested_by", UUID.class),
                rs.getTimestamp("created_at").toInstant());
    }

    // --- releases

    private static final String RELEASE_COLUMNS = """
            id, project_id, release_no, release_key, version_label, commit_sha, status, manifest::text AS manifest,
            manifest_sha256, package_path, package_sha256, package_size, detail, approval_id, job_id, created_by, created_at,
            released_at, superseded_at""";

    public int nextReleaseNo(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(release_no), 0) + 1 FROM releases WHERE project_id = :p").param("p", projectId)
                .query(Integer.class).single();
    }

    public void insertRelease(ReleaseRow r) {
        jdbc.sql("""
                        INSERT INTO releases (id, project_id, release_no, release_key, version_label, commit_sha, status, detail,
                               created_by, created_at)
                        VALUES (:id, :p, :n, :k, :l, :c, :s, :d, :by, :at)""")
                .param("id", r.id()).param("p", r.projectId()).param("n", r.releaseNo()).param("k", r.releaseKey())
                .param("l", r.versionLabel()).param("c", r.commitSha()).param("s", r.status()).param("d", r.detail())
                .param("by", r.createdBy()).param("at", ts(r.createdAt())).update();
    }

    public Optional<ReleaseRow> release(UUID id) {
        return jdbc.sql("SELECT " + RELEASE_COLUMNS + " FROM releases WHERE id = :id").param("id", id)
                .query(JdbcReleaseStore::release).optional();
    }

    public Optional<ReleaseRow> releaseByKey(UUID projectId, String key) {
        return jdbc.sql("SELECT " + RELEASE_COLUMNS + " FROM releases WHERE project_id = :p AND release_key = :k")
                .param("p", projectId).param("k", key).query(JdbcReleaseStore::release).optional();
    }

    public List<ReleaseRow> releases(UUID projectId) {
        return jdbc.sql("SELECT " + RELEASE_COLUMNS + " FROM releases WHERE project_id = :p ORDER BY release_no DESC")
                .param("p", projectId).query(JdbcReleaseStore::release).list();
    }

    /** The release in preparation or awaiting approval, if any. */
    public Optional<ReleaseRow> open(UUID projectId) {
        return jdbc.sql("SELECT " + RELEASE_COLUMNS + " FROM releases WHERE project_id = :p AND status IN ('PREPARING','CANDIDATE')")
                .param("p", projectId).query(JdbcReleaseStore::release).optional();
    }

    public void setJob(UUID id, UUID jobId) {
        jdbc.sql("UPDATE releases SET job_id = :j WHERE id = :id").param("j", jobId).param("id", id).update();
    }

    public int prepared(UUID id, String manifestJson, String manifestSha, String packagePath, String packageSha, long size) {
        return jdbc.sql("""
                        UPDATE releases SET status = 'CANDIDATE', manifest = :m::jsonb, manifest_sha256 = :ms, package_path = :pp,
                               package_sha256 = :ps, package_size = :size
                         WHERE id = :id AND status = 'PREPARING'""")
                .param("m", manifestJson).param("ms", manifestSha).param("pp", packagePath).param("ps", packageSha)
                .param("size", size).param("id", id).update();
    }

    public int failed(UUID id, String detail) {
        return jdbc.sql("UPDATE releases SET status = 'FAILED', detail = :d WHERE id = :id AND status = 'PREPARING'")
                .param("d", detail.length() > 1000 ? detail.substring(0, 1000) : detail).param("id", id).update();
    }

    public int supersede(UUID id, String detail, Instant at) {
        return jdbc.sql("""
                        UPDATE releases SET status = 'SUPERSEDED', detail = :d, superseded_at = :at
                         WHERE id = :id AND status IN ('PREPARING','CANDIDATE')""")
                .param("d", detail).param("at", ts(at)).param("id", id).update();
    }

    public void setApproval(UUID id, UUID approvalId) {
        jdbc.sql("UPDATE releases SET approval_id = :a WHERE id = :id").param("a", approvalId).param("id", id).update();
    }

    public int released(UUID id, UUID approvalId, Instant at) {
        return jdbc.sql("""
                        UPDATE releases SET status = 'RELEASED', approval_id = :a, released_at = :at
                         WHERE id = :id AND status = 'CANDIDATE'""")
                .param("a", approvalId).param("at", ts(at)).param("id", id).update();
    }

    private static ReleaseRow release(ResultSet rs, int n) throws SQLException {
        long size = rs.getLong("package_size");
        return new ReleaseRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getInt("release_no"),
                rs.getString("release_key"), rs.getString("version_label"), rs.getString("commit_sha"), rs.getString("status"),
                rs.getString("manifest"), rs.getString("manifest_sha256"), rs.getString("package_path"),
                rs.getString("package_sha256"), rs.wasNull() ? null : size, rs.getString("detail"),
                rs.getObject("approval_id", UUID.class), rs.getObject("job_id", UUID.class), rs.getObject("created_by", UUID.class),
                rs.getTimestamp("created_at").toInstant(), instant(rs, "released_at"), instant(rs, "superseded_at"));
    }

    // --- artifacts

    public void insertArtifact(ArtifactRow a) {
        jdbc.sql("""
                        INSERT INTO release_artifacts (id, release_id, kind, name, storage_path, sha256, size_bytes, created_at)
                        VALUES (:id, :r, :k, :n, :p, :s, :z, :at)""")
                .param("id", a.id()).param("r", a.releaseId()).param("k", a.kind()).param("n", a.name()).param("p", a.storagePath())
                .param("s", a.sha256()).param("z", a.sizeBytes()).param("at", ts(a.createdAt())).update();
    }

    public List<ArtifactRow> artifacts(UUID releaseId) {
        return jdbc.sql("SELECT * FROM release_artifacts WHERE release_id = :r ORDER BY kind, name").param("r", releaseId)
                .query((rs, n) -> new ArtifactRow(rs.getObject("id", UUID.class), rs.getObject("release_id", UUID.class),
                        rs.getString("kind"), rs.getString("name"), rs.getString("storage_path"), rs.getString("sha256"),
                        rs.getLong("size_bytes"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }
}
