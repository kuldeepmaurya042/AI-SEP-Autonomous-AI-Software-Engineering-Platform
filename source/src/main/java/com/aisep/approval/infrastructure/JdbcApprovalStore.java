package com.aisep.approval.infrastructure;

import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Checkpoint;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code approval_policies}, {@code approvals} and {@code destructive_authorizations} (SDD 12.2). */
@Repository
public class JdbcApprovalStore {

    public record AuthorizationRow(UUID id, UUID projectId, String operation, String target, String reason,
            UUID requestedBy, Instant requestedAt, String status, @Nullable UUID approvedBy,
            @Nullable Instant approvedAt, @Nullable Instant expiresAt, @Nullable Instant usedAt) {}

    private final JdbcClient jdbc;

    JdbcApprovalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // Policies ----------------------------------------------------------------------------------

    public Map<Checkpoint, Boolean> policies() {
        Map<Checkpoint, Boolean> result = new EnumMap<>(Checkpoint.class);
        jdbc.sql("SELECT checkpoint, mandatory_all_modes FROM approval_policies")
                .query((rs, n) -> result.put(Checkpoint.valueOf(rs.getString(1)), rs.getBoolean(2))).list();
        result.keySet().removeIf(c -> !c.workflow());
        return result;
    }

    public void setPolicy(Checkpoint checkpoint, boolean mandatory, UUID actor) {
        jdbc.sql("UPDATE approval_policies SET mandatory_all_modes = :m, updated_by = :a, updated_at = now() WHERE checkpoint = :c")
                .param("m", mandatory).param("a", actor).param("c", checkpoint.name()).update();
    }

    // Approvals ---------------------------------------------------------------------------------

    public void insert(UUID id, UUID projectId, Checkpoint checkpoint, String type, String artifactId, String hash,
            String summary, @Nullable UUID requestedBy, Instant at) {
        jdbc.sql("""
                        INSERT INTO approvals (id, project_id, checkpoint, artifact_type, artifact_id, artifact_hash, summary,
                            requested_by, requested_at, decision)
                        VALUES (:id, :p, :c, :t, :a, :h, :s, :by, :at, 'PENDING')
                        """)
                .param("id", id).param("p", projectId).param("c", checkpoint.name()).param("t", type)
                .param("a", artifactId).param("h", hash).param("s", summary).param("by", requestedBy)
                .param("at", Timestamp.from(at)).update();
    }

    /** Supersedes the open request of the checkpoint, if any. */
    public int supersedePending(UUID projectId, Checkpoint checkpoint) {
        return jdbc.sql("UPDATE approvals SET decision = 'SUPERSEDED' WHERE project_id = :p AND checkpoint = :c AND decision = 'PENDING'")
                .param("p", projectId).param("c", checkpoint.name()).update();
    }

    /** Supersedes the open request for one artifact at a checkpoint, if any (deliverable approvals). */
    public int supersedePending(UUID projectId, Checkpoint checkpoint, String artifactType, String artifactId) {
        return jdbc.sql("""
                        UPDATE approvals SET decision = 'SUPERSEDED'
                         WHERE project_id = :p AND checkpoint = :c AND artifact_type = :t AND artifact_id = :a
                           AND decision = 'PENDING'""")
                .param("p", projectId).param("c", checkpoint.name()).param("t", artifactType).param("a", artifactId).update();
    }

    public void supersede(UUID id) {
        jdbc.sql("UPDATE approvals SET decision = 'SUPERSEDED' WHERE id = :id AND decision = 'PENDING'").param("id", id).update();
    }

    public void decide(UUID id, String decision, UUID decidedBy, String role, String type, @Nullable String comment, Instant at) {
        jdbc.sql("""
                        UPDATE approvals SET decision = :d, decided_by = :by, decider_role = :role, decision_type = :type,
                            comment = :comment, decided_at = :at WHERE id = :id AND decision = 'PENDING'
                        """)
                .param("d", decision).param("by", decidedBy).param("role", role).param("type", type)
                .param("comment", comment).param("at", Timestamp.from(at)).param("id", id).update();
    }

    public Optional<ApprovalView> find(UUID id) {
        return jdbc.sql("SELECT * FROM approvals WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
    }

    public Optional<ApprovalView> lock(UUID id) {
        return jdbc.sql("SELECT * FROM approvals WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> map(rs)).optional();
    }

    public Optional<ApprovalView> latest(UUID projectId, Checkpoint checkpoint, String type, String artifactId) {
        return jdbc.sql("""
                        SELECT * FROM approvals WHERE project_id = :p AND checkpoint = :c AND artifact_type = :t
                            AND artifact_id = :a AND decision <> 'SUPERSEDED' ORDER BY requested_at DESC, id DESC LIMIT 1
                        """)
                .param("p", projectId).param("c", checkpoint.name()).param("t", type).param("a", artifactId)
                .query((rs, n) -> map(rs)).optional();
    }

    public List<ApprovalView> history(UUID projectId) {
        return jdbc.sql("SELECT * FROM approvals WHERE project_id = :p ORDER BY requested_at DESC, id DESC LIMIT 500")
                .param("p", projectId).query((rs, n) -> map(rs)).list();
    }

    public List<ApprovalView> decidedBy(UUID userId, int limit) {
        return jdbc.sql("SELECT * FROM approvals WHERE decided_by = :u ORDER BY decided_at DESC LIMIT :l")
                .param("u", userId).param("l", limit).query((rs, n) -> map(rs)).list();
    }

    public Optional<UUID> projectOfApproval(UUID id) {
        return jdbc.sql("SELECT project_id FROM approvals WHERE id = :id").param("id", id).query(UUID.class).optional();
    }

    // Destructive authorizations -------------------------------------------------------------------

    public void insertAuthorization(UUID id, UUID projectId, String operation, String target, String reason,
            UUID requestedBy, Instant at) {
        jdbc.sql("""
                        INSERT INTO destructive_authorizations (id, project_id, operation, target, reason, requested_by,
                            requested_at, status) VALUES (:id, :p, :o, :t, :r, :by, :at, 'REQUESTED')
                        """)
                .param("id", id).param("p", projectId).param("o", operation).param("t", target).param("r", reason)
                .param("by", requestedBy).param("at", Timestamp.from(at)).update();
    }

    public Optional<AuthorizationRow> lockAuthorization(UUID id) {
        return jdbc.sql("SELECT * FROM destructive_authorizations WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, n) -> mapAuthorization(rs)).optional();
    }

    public void decideAuthorization(UUID id, boolean approve, UUID by, Instant at, Instant expires) {
        jdbc.sql("""
                        UPDATE destructive_authorizations SET status = :s, approved_by = :by, approved_at = :at,
                            expires_at = :exp WHERE id = :id AND status = 'REQUESTED'
                        """)
                .param("s", approve ? "APPROVED" : "REJECTED").param("by", approve ? by : null)
                .param("at", approve ? Timestamp.from(at) : null).param("exp", approve ? Timestamp.from(expires) : null)
                .param("id", id).update();
    }

    public List<AuthorizationRow> authorizations(UUID projectId) {
        return jdbc.sql("SELECT * FROM destructive_authorizations WHERE project_id = :p ORDER BY requested_at DESC LIMIT 200")
                .param("p", projectId).query((rs, n) -> mapAuthorization(rs)).list();
    }

    public boolean authorized(UUID userId, UUID projectId, String operation, String target, Instant now) {
        return jdbc.sql("""
                        SELECT count(*) FROM destructive_authorizations WHERE project_id = :p AND requested_by = :u
                            AND operation = :o AND target = :t AND status = 'APPROVED' AND expires_at > :now
                        """)
                .param("p", projectId).param("u", userId).param("o", operation).param("t", target)
                .param("now", Timestamp.from(now)).query(Long.class).single() > 0;
    }

    /** Marks the oldest matching valid authorization as used; returns its ID. */
    public Optional<UUID> consume(UUID userId, UUID projectId, String operation, String target, Instant now) {
        return jdbc.sql("""
                        UPDATE destructive_authorizations SET status = 'USED', used_at = :now
                        WHERE id = (SELECT id FROM destructive_authorizations WHERE project_id = :p AND requested_by = :u
                            AND operation = :o AND target = :t AND status = 'APPROVED' AND expires_at > :now
                            ORDER BY approved_at LIMIT 1 FOR UPDATE)
                        RETURNING id
                        """)
                .param("p", projectId).param("u", userId).param("o", operation).param("t", target)
                .param("now", Timestamp.from(now)).query(UUID.class).optional();
    }

    public Optional<UUID> projectOfAuthorization(UUID id) {
        return jdbc.sql("SELECT project_id FROM destructive_authorizations WHERE id = :id").param("id", id)
                .query(UUID.class).optional();
    }

    // Mapping ------------------------------------------------------------------------------------

    private static ApprovalView map(ResultSet rs) throws SQLException {
        return new ApprovalView(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                Checkpoint.valueOf(rs.getString("checkpoint")), rs.getString("artifact_type"), rs.getString("artifact_id"),
                rs.getString("artifact_hash"), rs.getString("summary"), rs.getObject("requested_by", UUID.class),
                rs.getTimestamp("requested_at").toInstant(), rs.getString("decision"), rs.getObject("decided_by", UUID.class),
                rs.getString("decider_role"), rs.getString("decision_type"), rs.getString("comment"), instant(rs, "decided_at"));
    }

    private static AuthorizationRow mapAuthorization(ResultSet rs) throws SQLException {
        return new AuthorizationRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("operation"), rs.getString("target"), rs.getString("reason"),
                rs.getObject("requested_by", UUID.class), rs.getTimestamp("requested_at").toInstant(), rs.getString("status"),
                rs.getObject("approved_by", UUID.class), instant(rs, "approved_at"), instant(rs, "expires_at"),
                instant(rs, "used_at"));
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
