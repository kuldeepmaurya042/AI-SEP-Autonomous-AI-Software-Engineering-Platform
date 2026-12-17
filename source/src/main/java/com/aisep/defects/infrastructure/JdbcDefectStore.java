package com.aisep.defects.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Defects, their links, transitions and Owner requests (SDD 12.2, defects rows). */
@Repository
public class JdbcDefectStore {

    public record DefectRow(UUID id, UUID projectId, String defectKey, String title, String description, String severity,
            String status, String stepsToReproduce, String expected, String actual, String environment, String source,
            @Nullable UUID assigneeId, @Nullable String fixCommit, @Nullable Instant fixedAt, UUID createdBy,
            @Nullable UUID agentSessionId, Instant createdAt, Instant updatedAt, int version) {}

    public record LinkRow(UUID id, UUID defectId, String linkType, String target, String label, @Nullable UUID createdBy,
            Instant createdAt) {}

    public record TransitionRow(UUID id, String issueType, UUID issueId, UUID projectId, @Nullable String fromStatus,
            String toStatus, @Nullable UUID actorId, String actorKind, @Nullable String agentRole, @Nullable UUID jobId,
            @Nullable UUID agentSessionId, String comment, String evidenceJson, Instant at) {}

    public record RequestRow(UUID id, UUID defectId, UUID projectId, String targetStatus, String justification,
            UUID requestedBy, @Nullable UUID agentSessionId, String status, @Nullable UUID decidedBy,
            @Nullable String decisionComment, Instant createdAt, @Nullable Instant decidedAt) {}

    /** List filters (FR-DEF-007); null means any. */
    public record Filter(@Nullable List<String> statuses, @Nullable List<String> severities, @Nullable UUID assigneeId,
            @Nullable String text) {}

    private final JdbcClient jdbc;

    JdbcDefectStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('defects:' || :p, 0))").param("p", projectId.toString())
                .query().singleRow();
    }

    public int nextNumber(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(CAST(SUBSTRING(defect_key FROM 5) AS INT)), 0) + 1 FROM defects WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
    }

    public void insert(DefectRow d) {
        jdbc.sql("""
                        INSERT INTO defects (id, project_id, defect_key, title, description, severity, status, steps_to_reproduce,
                            expected, actual, environment, source, assignee_id, fix_commit, fixed_at, created_by, agent_session_id,
                            created_at, updated_at, version)
                        VALUES (:id, :p, :k, :t, :d, :sev, :st, :steps, :exp, :act, :env, :src, :asg, :fc, :fa, :by, :sess, :at,
                            :at, 1)
                        """)
                .param("id", d.id()).param("p", d.projectId()).param("k", d.defectKey()).param("t", d.title())
                .param("d", d.description()).param("sev", d.severity()).param("st", d.status())
                .param("steps", d.stepsToReproduce()).param("exp", d.expected()).param("act", d.actual())
                .param("env", d.environment()).param("src", d.source()).param("asg", d.assigneeId()).param("fc", d.fixCommit())
                .param("fa", d.fixedAt() == null ? null : ts(d.fixedAt())).param("by", d.createdBy())
                .param("sess", d.agentSessionId()).param("at", ts(d.createdAt())).update();
    }

    private static DefectRow defect(ResultSet rs) throws SQLException {
        return new DefectRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("defect_key"),
                rs.getString("title"), rs.getString("description"), rs.getString("severity"), rs.getString("status"),
                rs.getString("steps_to_reproduce"), rs.getString("expected"), rs.getString("actual"), rs.getString("environment"),
                rs.getString("source"), rs.getObject("assignee_id", UUID.class), rs.getString("fix_commit"),
                instant(rs, "fixed_at"), rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getInt("version"));
    }

    public Optional<DefectRow> defect(UUID id) {
        return jdbc.sql("SELECT * FROM defects WHERE id = :id").param("id", id).query((rs, n) -> defect(rs)).optional();
    }

    /** Locks the row for a transition. */
    public Optional<DefectRow> defectForUpdate(UUID id) {
        return jdbc.sql("SELECT * FROM defects WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> defect(rs)).optional();
    }

    public Optional<DefectRow> defectByKey(UUID projectId, String key) {
        return jdbc.sql("SELECT * FROM defects WHERE project_id = :p AND defect_key = :k").param("p", projectId).param("k", key)
                .query((rs, n) -> defect(rs)).optional();
    }

    public List<DefectRow> defects(UUID projectId, Filter f) {
        StringBuilder sql = new StringBuilder("SELECT * FROM defects WHERE project_id = :p");
        Map<String, Object> params = new HashMap<>();
        params.put("p", projectId);
        if (f.statuses() != null && !f.statuses().isEmpty()) {
            sql.append(" AND status IN (:statuses)");
            params.put("statuses", f.statuses());
        }
        if (f.severities() != null && !f.severities().isEmpty()) {
            sql.append(" AND severity IN (:severities)");
            params.put("severities", f.severities());
        }
        if (f.assigneeId() != null) {
            sql.append(" AND assignee_id = :assignee");
            params.put("assignee", f.assigneeId());
        }
        if (f.text() != null && !f.text().isBlank()) {
            sql.append(" AND (title ILIKE :text OR description ILIKE :text OR defect_key ILIKE :text)");
            params.put("text", "%" + f.text().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        sql.append(" ORDER BY CASE severity WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'MEDIUM' THEN 2 WHEN 'LOW' THEN 3 ELSE 4 END,"
                + " defect_key");
        return jdbc.sql(sql.toString()).params(params).query((rs, n) -> defect(rs)).list();
    }

    public List<DefectRow> byStatus(UUID projectId, String status) {
        return jdbc.sql("SELECT * FROM defects WHERE project_id = :p AND status = :s").param("p", projectId).param("s", status)
                .query((rs, n) -> defect(rs)).list();
    }

    public void updateStatus(UUID id, String status, @Nullable UUID assigneeId, @Nullable String fixCommit,
            @Nullable Instant fixedAt, Instant at) {
        jdbc.sql("""
                        UPDATE defects SET status = :s, assignee_id = :a, fix_commit = :fc, fixed_at = :fa, updated_at = :at,
                               version = version + 1 WHERE id = :id
                        """)
                .param("s", status).param("a", assigneeId).param("fc", fixCommit).param("fa", fixedAt == null ? null : ts(fixedAt))
                .param("at", ts(at)).param("id", id).update();
    }

    public void updateFields(UUID id, String title, String description, String severity, String steps, String expected,
            String actual, String environment, Instant at) {
        jdbc.sql("""
                        UPDATE defects SET title = :t, description = :d, severity = :sev, steps_to_reproduce = :steps,
                               expected = :exp, actual = :act, environment = :env, updated_at = :at, version = version + 1
                         WHERE id = :id
                        """)
                .param("t", title).param("d", description).param("sev", severity).param("steps", steps).param("exp", expected)
                .param("act", actual).param("env", environment).param("at", ts(at)).param("id", id).update();
    }

    public Optional<UUID> projectOf(UUID defectId) {
        return jdbc.sql("SELECT project_id FROM defects WHERE id = :id").param("id", defectId).query(UUID.class).optional();
    }

    // Links --------------------------------------------------------------------------------------------

    public boolean addLink(UUID defectId, String type, String target, String label, @Nullable UUID by, Instant at) {
        return jdbc.sql("""
                        INSERT INTO defect_links (id, defect_id, link_type, target, label, created_by, created_at)
                        VALUES (gen_random_uuid(), :d, :t, :target, :l, :by, :at) ON CONFLICT DO NOTHING
                        """)
                .param("d", defectId).param("t", type).param("target", target).param("l", label).param("by", by)
                .param("at", ts(at)).update() == 1;
    }

    public List<LinkRow> links(UUID defectId) {
        return jdbc.sql("SELECT * FROM defect_links WHERE defect_id = :d ORDER BY link_type, created_at").param("d", defectId)
                .query((rs, n) -> new LinkRow(rs.getObject("id", UUID.class), rs.getObject("defect_id", UUID.class),
                        rs.getString("link_type"), rs.getString("target"), rs.getString("label"),
                        rs.getObject("created_by", UUID.class), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    /** Link targets of one type for many defects (for export). */
    public Map<UUID, List<String>> linkTargets(List<UUID> defectIds, String type) {
        Map<UUID, List<String>> out = new HashMap<>();
        if (defectIds.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT defect_id, target FROM defect_links WHERE defect_id IN (:ids) AND link_type = :t ORDER BY target")
                .param("ids", defectIds).param("t", type)
                .query((rs, n) -> out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(rs.getString(2)))
                .list();
        return out;
    }

    // Transitions --------------------------------------------------------------------------------------

    public void insertTransition(TransitionRow t) {
        jdbc.sql("""
                        INSERT INTO issue_transitions (id, issue_type, issue_id, project_id, from_status, to_status, actor_id,
                            actor_kind, agent_role, job_id, agent_session_id, comment, evidence, at)
                        VALUES (:id, :type, :issue, :p, :from, :to, :actor, :kind, :role, :job, :sess, :c, CAST(:ev AS JSONB), :at)
                        """)
                .param("id", t.id()).param("type", t.issueType()).param("issue", t.issueId()).param("p", t.projectId())
                .param("from", t.fromStatus()).param("to", t.toStatus()).param("actor", t.actorId()).param("kind", t.actorKind())
                .param("role", t.agentRole()).param("job", t.jobId()).param("sess", t.agentSessionId()).param("c", t.comment())
                .param("ev", t.evidenceJson()).param("at", ts(t.at())).update();
    }

    public List<TransitionRow> transitions(String type, UUID issueId) {
        return jdbc.sql("SELECT * FROM issue_transitions WHERE issue_type = :t AND issue_id = :i ORDER BY at, id")
                .param("t", type).param("i", issueId)
                .query((rs, n) -> new TransitionRow(rs.getObject("id", UUID.class), rs.getString("issue_type"),
                        rs.getObject("issue_id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("from_status"),
                        rs.getString("to_status"), rs.getObject("actor_id", UUID.class), rs.getString("actor_kind"),
                        rs.getString("agent_role"), rs.getObject("job_id", UUID.class), rs.getObject("agent_session_id", UUID.class),
                        rs.getString("comment"), rs.getString("evidence"), rs.getTimestamp("at").toInstant()))
                .list();
    }

    // Owner requests -----------------------------------------------------------------------------------

    public void insertRequest(RequestRow r) {
        jdbc.sql("""
                        INSERT INTO defect_owner_requests (id, defect_id, project_id, target_status, justification, requested_by,
                            agent_session_id, status, created_at)
                        VALUES (:id, :d, :p, :t, :j, :by, :sess, 'PENDING', :at)
                        """)
                .param("id", r.id()).param("d", r.defectId()).param("p", r.projectId()).param("t", r.targetStatus())
                .param("j", r.justification()).param("by", r.requestedBy()).param("sess", r.agentSessionId())
                .param("at", ts(r.createdAt())).update();
    }

    private static RequestRow request(ResultSet rs) throws SQLException {
        return new RequestRow(rs.getObject("id", UUID.class), rs.getObject("defect_id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getString("target_status"), rs.getString("justification"),
                rs.getObject("requested_by", UUID.class), rs.getObject("agent_session_id", UUID.class), rs.getString("status"),
                rs.getObject("decided_by", UUID.class), rs.getString("decision_comment"), rs.getTimestamp("created_at").toInstant(),
                instant(rs, "decided_at"));
    }

    public Optional<RequestRow> pendingRequest(UUID defectId) {
        return jdbc.sql("SELECT * FROM defect_owner_requests WHERE defect_id = :d AND status = 'PENDING'").param("d", defectId)
                .query((rs, n) -> request(rs)).optional();
    }

    public List<RequestRow> requests(UUID defectId) {
        return jdbc.sql("SELECT * FROM defect_owner_requests WHERE defect_id = :d ORDER BY created_at").param("d", defectId)
                .query((rs, n) -> request(rs)).list();
    }

    public List<RequestRow> pendingRequests(UUID projectId) {
        return jdbc.sql("SELECT * FROM defect_owner_requests WHERE project_id = :p AND status = 'PENDING' ORDER BY created_at")
                .param("p", projectId).query((rs, n) -> request(rs)).list();
    }

    public void decideRequest(UUID id, String status, @Nullable UUID by, @Nullable String comment, Instant at) {
        jdbc.sql("""
                        UPDATE defect_owner_requests SET status = :s, decided_by = :by, decision_comment = :c, decided_at = :at
                         WHERE id = :id AND status = 'PENDING'
                        """)
                .param("s", status).param("by", by).param("c", comment).param("at", ts(at)).param("id", id).update();
    }
}
