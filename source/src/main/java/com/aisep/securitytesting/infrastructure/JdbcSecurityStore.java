package com.aisep.securitytesting.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Security scopes, scans, findings, Owner requests and threat models (SDD 12, securitytesting tables). */
@Repository
public class JdbcSecurityStore {

    public record ScopeRow(UUID id, UUID projectId, int versionNo, String targetsJson, String toolsJson, Instant windowStart,
            Instant windowEnd, String authorizationStatement, String status, UUID createdBy, @Nullable UUID agentSessionId,
            @Nullable UUID confirmedBy, @Nullable Instant confirmedAt, Instant createdAt) {}

    public record ScanRow(UUID id, UUID projectId, UUID scopeId, String tool, String targetJson, String targetLabel,
            @Nullable UUID sandboxRunId, @Nullable UUID jobId, String purpose, String status, @Nullable String summaryJson,
            UUID requestedBy, @Nullable UUID agentSessionId, Instant createdAt, @Nullable Instant ingestedAt) {}

    public record FindingRow(UUID id, UUID projectId, String findingKey, String title, String description, @Nullable Integer cwe,
            String severity, String status, String tool, String ruleId, String locationJson, String fingerprint,
            String confirmation, @Nullable String reviewCategory, @Nullable UUID originScanId, @Nullable UUID lastSeenScanId,
            String evidenceJson, @Nullable UUID assigneeId, @Nullable String fixCommit, @Nullable Instant fixedAt, UUID createdBy,
            @Nullable UUID agentSessionId, Instant createdAt, Instant updatedAt, int version) {}

    public record RequestRow(UUID id, UUID findingId, UUID projectId, String targetStatus, String justification,
            UUID requestedBy, @Nullable UUID agentSessionId, String status, @Nullable UUID decidedBy,
            @Nullable String decisionComment, Instant createdAt, @Nullable Instant decidedAt) {}

    public record ThreatModelRow(UUID id, UUID projectId, int versionNo, String modelJson, String changeNote, UUID createdBy,
            @Nullable UUID agentSessionId, Instant createdAt) {}

    /** List filters; null means any. */
    public record Filter(@Nullable List<String> statuses, @Nullable List<String> severities, @Nullable String tool,
            @Nullable String confirmation, @Nullable String text) {}

    private final JdbcClient jdbc;

    JdbcSecurityStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static @Nullable Timestamp ts(@Nullable Instant i, boolean nullable) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('security:' || :p, 0))").param("p", projectId.toString())
                .query().singleRow();
    }

    // Scopes ------------------------------------------------------------------------------------------

    private static ScopeRow scope(ResultSet rs) throws SQLException {
        return new ScopeRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getInt("version_no"),
                rs.getString("targets"), rs.getString("tools"), rs.getTimestamp("window_start").toInstant(),
                rs.getTimestamp("window_end").toInstant(), rs.getString("authorization_statement"), rs.getString("status"),
                rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getObject("confirmed_by", UUID.class), instant(rs, "confirmed_at"), rs.getTimestamp("created_at").toInstant());
    }

    public int nextScopeVersion(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(version_no), 0) + 1 FROM security_scopes WHERE project_id = :p").param("p", projectId)
                .query(Integer.class).single();
    }

    public void insertScope(ScopeRow s) {
        jdbc.sql("""
                        INSERT INTO security_scopes (id, project_id, version_no, targets, tools, window_start, window_end,
                            authorization_statement, status, created_by, agent_session_id, created_at)
                        VALUES (:id, :p, :v, CAST(:t AS JSONB), CAST(:tools AS JSONB), :ws, :we, :auth, 'DRAFT', :by, :sess, :at)
                        """)
                .param("id", s.id()).param("p", s.projectId()).param("v", s.versionNo()).param("t", s.targetsJson())
                .param("tools", s.toolsJson()).param("ws", ts(s.windowStart())).param("we", ts(s.windowEnd()))
                .param("auth", s.authorizationStatement()).param("by", s.createdBy()).param("sess", s.agentSessionId())
                .param("at", ts(s.createdAt())).update();
    }

    public Optional<ScopeRow> scope(UUID id) {
        return jdbc.sql("SELECT * FROM security_scopes WHERE id = :id").param("id", id).query((rs, n) -> scope(rs)).optional();
    }

    public Optional<ScopeRow> scopeForUpdate(UUID id) {
        return jdbc.sql("SELECT * FROM security_scopes WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> scope(rs))
                .optional();
    }

    public Optional<ScopeRow> confirmedScope(UUID projectId) {
        return jdbc.sql("SELECT * FROM security_scopes WHERE project_id = :p AND status = 'CONFIRMED'").param("p", projectId)
                .query((rs, n) -> scope(rs)).optional();
    }

    public List<ScopeRow> scopes(UUID projectId) {
        return jdbc.sql("SELECT * FROM security_scopes WHERE project_id = :p ORDER BY version_no DESC").param("p", projectId)
                .query((rs, n) -> scope(rs)).list();
    }

    public void supersedeConfirmed(UUID projectId) {
        jdbc.sql("UPDATE security_scopes SET status = 'SUPERSEDED' WHERE project_id = :p AND status = 'CONFIRMED'")
                .param("p", projectId).update();
    }

    public void confirmScope(UUID id, UUID by, Instant at) {
        jdbc.sql("UPDATE security_scopes SET status = 'CONFIRMED', confirmed_by = :by, confirmed_at = :at WHERE id = :id")
                .param("id", id).param("by", by).param("at", ts(at)).update();
    }

    public Optional<UUID> projectOfScope(UUID id) {
        return jdbc.sql("SELECT project_id FROM security_scopes WHERE id = :id").param("id", id).query(UUID.class).optional();
    }

    // Scans ------------------------------------------------------------------------------------------

    private static ScanRow scan(ResultSet rs) throws SQLException {
        return new ScanRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("scope_id", UUID.class), rs.getString("tool"), rs.getString("target"), rs.getString("target_label"),
                rs.getObject("sandbox_run_id", UUID.class), rs.getObject("job_id", UUID.class), rs.getString("purpose"),
                rs.getString("status"), rs.getString("summary"), rs.getObject("requested_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), rs.getTimestamp("created_at").toInstant(), instant(rs, "ingested_at"));
    }

    public void insertScan(ScanRow s) {
        jdbc.sql("""
                        INSERT INTO security_scans (id, project_id, scope_id, tool, target, target_label, sandbox_run_id, job_id,
                            purpose, status, summary, requested_by, agent_session_id, created_at, ingested_at)
                        VALUES (:id, :p, :scope, :tool, CAST(:t AS JSONB), :label, :run, :job, :purpose, :st, CAST(:sum AS JSONB),
                            :by, :sess, :at, :ing)
                        """)
                .param("id", s.id()).param("p", s.projectId()).param("scope", s.scopeId()).param("tool", s.tool())
                .param("t", s.targetJson()).param("label", s.targetLabel()).param("run", s.sandboxRunId()).param("job", s.jobId())
                .param("purpose", s.purpose()).param("st", s.status()).param("sum", s.summaryJson()).param("by", s.requestedBy())
                .param("sess", s.agentSessionId()).param("at", ts(s.createdAt())).param("ing", ts(s.ingestedAt(), true)).update();
    }

    public Optional<ScanRow> scan(UUID id) {
        return jdbc.sql("SELECT * FROM security_scans WHERE id = :id").param("id", id).query((rs, n) -> scan(rs)).optional();
    }

    public Optional<ScanRow> scanByRun(UUID runId) {
        return jdbc.sql("SELECT * FROM security_scans WHERE sandbox_run_id = :r").param("r", runId).query((rs, n) -> scan(rs))
                .optional();
    }

    public Optional<ScanRow> scanByJob(UUID jobId) {
        return jdbc.sql("SELECT * FROM security_scans WHERE job_id = :j").param("j", jobId).query((rs, n) -> scan(rs)).optional();
    }

    public List<ScanRow> scans(UUID projectId) {
        return jdbc.sql("SELECT * FROM security_scans WHERE project_id = :p ORDER BY created_at DESC LIMIT 200")
                .param("p", projectId).query((rs, n) -> scan(rs)).list();
    }

    /** True when this call moved the scan from RUNNING to its final status (results recorded once). */
    public boolean finishScan(UUID id, String status, String summaryJson, Instant at) {
        return jdbc.sql("""
                        UPDATE security_scans SET status = :st, summary = CAST(:s AS JSONB), ingested_at = :at
                        WHERE id = :id AND status = 'RUNNING'
                        """).param("id", id).param("st", status).param("s", summaryJson).param("at", ts(at)).update() == 1;
    }

    // Findings ---------------------------------------------------------------------------------------

    private static FindingRow finding(ResultSet rs) throws SQLException {
        int cwe = rs.getInt("cwe");
        return new FindingRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("finding_key"),
                rs.getString("title"), rs.getString("description"), rs.wasNull() ? null : cwe, rs.getString("severity"),
                rs.getString("status"), rs.getString("tool"), rs.getString("rule_id"), rs.getString("location"),
                rs.getString("fingerprint"), rs.getString("confirmation"), rs.getString("review_category"),
                rs.getObject("origin_scan_id", UUID.class), rs.getObject("last_seen_scan_id", UUID.class),
                rs.getString("evidence"), rs.getObject("assignee_id", UUID.class), rs.getString("fix_commit"),
                instant(rs, "fixed_at"), rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getInt("version"));
    }

    public int nextFindingNumber(UUID projectId) {
        return jdbc.sql("""
                        SELECT COALESCE(MAX(CAST(SUBSTRING(finding_key FROM 4) AS INT)), 0) + 1 FROM security_findings
                        WHERE project_id = :p""").param("p", projectId).query(Integer.class).single();
    }

    public void insertFinding(FindingRow f) {
        jdbc.sql("""
                        INSERT INTO security_findings (id, project_id, finding_key, title, description, cwe, severity, status, tool,
                            rule_id, location, fingerprint, confirmation, review_category, origin_scan_id, last_seen_scan_id,
                            evidence, created_by, agent_session_id, created_at, updated_at, version)
                        VALUES (:id, :p, :k, :t, :d, :cwe, :sev, :st, :tool, :rule, CAST(:loc AS JSONB), :fp, :conf, :cat, :origin,
                            :origin, CAST(:ev AS JSONB), :by, :sess, :at, :at, 1)
                        """)
                .param("id", f.id()).param("p", f.projectId()).param("k", f.findingKey()).param("t", f.title())
                .param("d", f.description()).param("cwe", f.cwe()).param("sev", f.severity()).param("st", f.status())
                .param("tool", f.tool()).param("rule", f.ruleId()).param("loc", f.locationJson()).param("fp", f.fingerprint())
                .param("conf", f.confirmation()).param("cat", f.reviewCategory()).param("origin", f.originScanId())
                .param("ev", f.evidenceJson()).param("by", f.createdBy()).param("sess", f.agentSessionId())
                .param("at", ts(f.createdAt())).update();
    }

    public Optional<FindingRow> finding(UUID id) {
        return jdbc.sql("SELECT * FROM security_findings WHERE id = :id").param("id", id).query((rs, n) -> finding(rs)).optional();
    }

    public Optional<FindingRow> findingForUpdate(UUID id) {
        return jdbc.sql("SELECT * FROM security_findings WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, n) -> finding(rs)).optional();
    }

    public Optional<FindingRow> findingByKey(UUID projectId, String key) {
        return jdbc.sql("SELECT * FROM security_findings WHERE project_id = :p AND finding_key = :k").param("p", projectId)
                .param("k", key).query((rs, n) -> finding(rs)).optional();
    }

    public Optional<FindingRow> findingByFingerprint(UUID projectId, String fingerprint) {
        return jdbc.sql("SELECT * FROM security_findings WHERE project_id = :p AND fingerprint = :f FOR UPDATE")
                .param("p", projectId).param("f", fingerprint).query((rs, n) -> finding(rs)).optional();
    }

    public List<FindingRow> findings(UUID projectId, Filter f) {
        StringBuilder sql = new StringBuilder("SELECT * FROM security_findings WHERE project_id = :p");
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
        if (f.tool() != null) {
            sql.append(" AND tool = :tool");
            params.put("tool", f.tool());
        }
        if (f.confirmation() != null) {
            sql.append(" AND confirmation = :conf");
            params.put("conf", f.confirmation());
        }
        if (f.text() != null && !f.text().isBlank()) {
            sql.append(" AND (title ILIKE :text OR finding_key ILIKE :text OR rule_id ILIKE :text)");
            params.put("text", "%" + f.text().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        sql.append(" ORDER BY CASE severity WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'MEDIUM' THEN 2 WHEN 'LOW' THEN 3 ELSE 4 END,"
                + " finding_key");
        return jdbc.sql(sql.toString()).params(params).query((rs, n) -> finding(rs)).list();
    }

    public List<FindingRow> byStatus(UUID projectId, String status) {
        return jdbc.sql("SELECT * FROM security_findings WHERE project_id = :p AND status = :s").param("p", projectId)
                .param("s", status).query((rs, n) -> finding(rs)).list();
    }

    public void updateStatus(UUID id, String status, @Nullable UUID assigneeId, @Nullable String fixCommit, @Nullable Instant fixedAt,
            Instant at) {
        jdbc.sql("""
                        UPDATE security_findings SET status = :st, assignee_id = :a, fix_commit = :fc, fixed_at = :fa,
                            updated_at = :at, version = version + 1 WHERE id = :id
                        """).param("id", id).param("st", status).param("a", assigneeId).param("fc", fixCommit)
                .param("fa", ts(fixedAt, true)).param("at", ts(at)).update();
    }

    public void markSeen(UUID id, UUID scanId, String evidenceJson, Instant at) {
        jdbc.sql("""
                        UPDATE security_findings SET last_seen_scan_id = :s, evidence = CAST(:ev AS JSONB), updated_at = :at
                        WHERE id = :id""").param("id", id).param("s", scanId).param("ev", evidenceJson).param("at", ts(at)).update();
    }

    public void confirm(UUID id, String evidenceJson, Instant at) {
        jdbc.sql("""
                        UPDATE security_findings SET confirmation = 'CONFIRMED', evidence = CAST(:ev AS JSONB), updated_at = :at,
                            version = version + 1 WHERE id = :id""").param("id", id).param("ev", evidenceJson).param("at", ts(at))
                .update();
    }

    public Optional<UUID> projectOfFinding(UUID id) {
        return jdbc.sql("SELECT project_id FROM security_findings WHERE id = :id").param("id", id).query(UUID.class).optional();
    }

    // Owner requests ---------------------------------------------------------------------------------

    private static RequestRow request(ResultSet rs) throws SQLException {
        return new RequestRow(rs.getObject("id", UUID.class), rs.getObject("finding_id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getString("target_status"), rs.getString("justification"),
                rs.getObject("requested_by", UUID.class), rs.getObject("agent_session_id", UUID.class), rs.getString("status"),
                rs.getObject("decided_by", UUID.class), rs.getString("decision_comment"), rs.getTimestamp("created_at").toInstant(),
                instant(rs, "decided_at"));
    }

    public void insertRequest(RequestRow r) {
        jdbc.sql("""
                        INSERT INTO finding_owner_requests (id, finding_id, project_id, target_status, justification, requested_by,
                            agent_session_id, status, created_at)
                        VALUES (:id, :f, :p, :t, :j, :by, :sess, 'PENDING', :at)
                        """).param("id", r.id()).param("f", r.findingId()).param("p", r.projectId()).param("t", r.targetStatus())
                .param("j", r.justification()).param("by", r.requestedBy()).param("sess", r.agentSessionId())
                .param("at", ts(r.createdAt())).update();
    }

    public Optional<RequestRow> pendingRequest(UUID findingId) {
        return jdbc.sql("SELECT * FROM finding_owner_requests WHERE finding_id = :f AND status = 'PENDING'").param("f", findingId)
                .query((rs, n) -> request(rs)).optional();
    }

    public List<RequestRow> requests(UUID findingId) {
        return jdbc.sql("SELECT * FROM finding_owner_requests WHERE finding_id = :f ORDER BY created_at DESC").param("f", findingId)
                .query((rs, n) -> request(rs)).list();
    }

    public void decideRequest(UUID id, String status, @Nullable UUID by, @Nullable String comment, Instant at) {
        jdbc.sql("""
                        UPDATE finding_owner_requests SET status = :st, decided_by = :by, decision_comment = :c, decided_at = :at
                        WHERE id = :id AND status = 'PENDING'
                        """).param("id", id).param("st", status).param("by", by).param("c", comment).param("at", ts(at)).update();
    }

    // Threat models ----------------------------------------------------------------------------------

    private static ThreatModelRow model(ResultSet rs) throws SQLException {
        return new ThreatModelRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getInt("version_no"),
                rs.getString("model"), rs.getString("change_note"), rs.getObject("created_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), rs.getTimestamp("created_at").toInstant());
    }

    public void insertThreatModel(ThreatModelRow m) {
        jdbc.sql("""
                        INSERT INTO threat_models (id, project_id, version_no, model, change_note, created_by, agent_session_id,
                            created_at)
                        VALUES (:id, :p, (SELECT COALESCE(MAX(version_no), 0) + 1 FROM threat_models WHERE project_id = :p),
                            CAST(:m AS JSONB), :note, :by, :sess, :at)
                        """).param("id", m.id()).param("p", m.projectId()).param("m", m.modelJson()).param("note", m.changeNote())
                .param("by", m.createdBy()).param("sess", m.agentSessionId()).param("at", ts(m.createdAt())).update();
    }

    public Optional<ThreatModelRow> latestThreatModel(UUID projectId) {
        return jdbc.sql("SELECT * FROM threat_models WHERE project_id = :p ORDER BY version_no DESC LIMIT 1").param("p", projectId)
                .query((rs, n) -> model(rs)).optional();
    }

    public List<ThreatModelRow> threatModels(UUID projectId) {
        return jdbc.sql("SELECT * FROM threat_models WHERE project_id = :p ORDER BY version_no DESC").param("p", projectId)
                .query((rs, n) -> model(rs)).list();
    }
}
