package com.aisep.requirements.infrastructure;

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

/** Tables of the requirements module (migration V202611051000). */
@Repository
public class JdbcRequirementStore {

    public record RequirementRow(UUID id, UUID projectId, String reqKey, String type, String status, int currentVersion,
            Instant createdAt, Instant updatedAt) {}

    public record VersionRow(UUID id, UUID requirementId, int versionNo, String type, String status, String text,
            String priority, String acceptanceCriteria, String sourceRefsJson, String rationale, String changeNote,
            UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    /** A requirement with its current version. */
    public record Current(RequirementRow requirement, VersionRow version) {}

    public record RoundRow(UUID id, UUID projectId, int roundNo, String kind, String coverageJson,
            @Nullable UUID agentSessionId, UUID createdBy, Instant createdAt) {}

    public record QuestionRow(UUID id, UUID projectId, UUID roundId, String questionKey, String relatedReqKeysJson,
            String category, @Nullable String lens, String text, String reason, String impact, String priority,
            String suggestedAnswersJson, @Nullable UUID parentQuestionId, @Nullable UUID duplicateOfId, String status,
            Instant createdAt, Instant updatedAt) {}

    public record AnswerRow(UUID id, UUID questionId, String answerText, String selectedOptionsJson, boolean asAssumption,
            boolean finalAnswer, UUID answeredBy, Instant createdAt) {}

    public record RegisterRow(UUID id, UUID projectId, String register, String entryKey, String text, String attributesJson,
            String source, @Nullable UUID questionId, UUID createdBy, Instant createdAt) {}

    public record BaselineRow(UUID id, UUID projectId, int baselineNo, String status, String contentHash,
            String registersJson, String summary, @Nullable UUID approvalId, @Nullable UUID changeRequestId, UUID createdBy,
            Instant createdAt, @Nullable Instant decidedAt) {}

    public record ChangeRequestRow(UUID id, UUID projectId, String crKey, String title, String description,
            String changesJson, String status, String contentHash, @Nullable UUID approvalId, int baselineFrom,
            @Nullable Integer baselineTo, UUID createdBy, Instant createdAt, @Nullable Instant decidedAt) {}

    private final JdbcClient jdbc;

    JdbcRequirementStore(JdbcClient jdbc) {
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

    private static @Nullable UUID uuid(ResultSet rs, String col) throws SQLException {
        return rs.getObject(col, UUID.class);
    }

    /** Next number for a key prefix in the project; numbers are never handed out twice. */
    public int nextKey(UUID projectId, String prefix) {
        return jdbc.sql("""
                        INSERT INTO requirement_key_counters (project_id, prefix, next_value) VALUES (:p, :x, 2)
                        ON CONFLICT (project_id, prefix) DO UPDATE SET next_value = requirement_key_counters.next_value + 1
                        RETURNING next_value - 1
                        """)
                .param("p", projectId).param("x", prefix).query(Integer.class).single();
    }

    // Requirements ----------------------------------------------------------------------------------

    private static RequirementRow requirement(ResultSet rs) throws SQLException {
        return new RequirementRow(uuid(rs, "id"), uuid(rs, "project_id"), rs.getString("req_key"), rs.getString("type"),
                rs.getString("status"), rs.getInt("current_version"), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static VersionRow version(ResultSet rs, String p) throws SQLException {
        return new VersionRow(uuid(rs, p + "id"), uuid(rs, p + "requirement_id"), rs.getInt(p + "version_no"),
                rs.getString(p + "type"), rs.getString(p + "status"), rs.getString(p + "text"), rs.getString(p + "priority"),
                rs.getString(p + "acceptance_criteria"), rs.getString(p + "source_refs"), rs.getString(p + "rationale"),
                rs.getString(p + "change_note"), uuid(rs, p + "created_by"), uuid(rs, p + "agent_session_id"),
                instant(rs, p + "created_at"));
    }

    private static final String CURRENT = """
            SELECT r.*, v.id AS v_id, v.requirement_id AS v_requirement_id, v.version_no AS v_version_no, v.type AS v_type,
                   v.status AS v_status, v.text AS v_text, v.priority AS v_priority,
                   v.acceptance_criteria AS v_acceptance_criteria, v.source_refs AS v_source_refs,
                   v.rationale AS v_rationale, v.change_note AS v_change_note, v.created_by AS v_created_by,
                   v.agent_session_id AS v_agent_session_id, v.created_at AS v_created_at
            FROM requirements r JOIN requirement_versions v ON v.requirement_id = r.id AND v.version_no = r.current_version
            """;

    public List<Current> current(UUID projectId) {
        return jdbc.sql(CURRENT + " WHERE r.project_id = :p ORDER BY r.req_key").param("p", projectId)
                .query((rs, n) -> new Current(requirement(rs), version(rs, "v_"))).list();
    }

    public Optional<Current> current(UUID projectId, String reqKey) {
        return jdbc.sql(CURRENT + " WHERE r.project_id = :p AND r.req_key = :k").param("p", projectId).param("k", reqKey)
                .query((rs, n) -> new Current(requirement(rs), version(rs, "v_"))).optional();
    }

    public Optional<Current> currentById(UUID requirementId) {
        return jdbc.sql(CURRENT + " WHERE r.id = :id").param("id", requirementId)
                .query((rs, n) -> new Current(requirement(rs), version(rs, "v_"))).optional();
    }

    public Optional<RequirementRow> lock(UUID requirementId) {
        return jdbc.sql("SELECT * FROM requirements WHERE id = :id FOR UPDATE").param("id", requirementId)
                .query((rs, n) -> requirement(rs)).optional();
    }

    public Optional<UUID> projectOf(UUID requirementId) {
        return jdbc.sql("SELECT project_id FROM requirements WHERE id = :id").param("id", requirementId).query(UUID.class)
                .optional();
    }

    public void insertRequirement(RequirementRow r) {
        jdbc.sql("INSERT INTO requirements (id, project_id, req_key, type, status, current_version, created_at, updated_at)"
                        + " VALUES (:id, :p, :k, :t, :s, :v, :at, :at)")
                .param("id", r.id()).param("p", r.projectId()).param("k", r.reqKey()).param("t", r.type())
                .param("s", r.status()).param("v", r.currentVersion()).param("at", ts(r.createdAt())).update();
    }

    public void setCurrent(UUID requirementId, int version, String type, String status, Instant at) {
        jdbc.sql("UPDATE requirements SET current_version = :v, type = :t, status = :s, updated_at = :at WHERE id = :id")
                .param("v", version).param("t", type).param("s", status).param("at", ts(at)).param("id", requirementId)
                .update();
    }

    public void insertVersion(VersionRow v) {
        jdbc.sql("""
                        INSERT INTO requirement_versions (id, requirement_id, version_no, type, status, text, priority,
                            acceptance_criteria, source_refs, rationale, change_note, created_by, agent_session_id, created_at)
                        VALUES (:id, :r, :v, :t, :s, :tx, :pr, :ac, CAST(:sr AS jsonb), :ra, :cn, :by, :as, :at)
                        """)
                .param("id", v.id()).param("r", v.requirementId()).param("v", v.versionNo()).param("t", v.type())
                .param("s", v.status()).param("tx", v.text()).param("pr", v.priority()).param("ac", v.acceptanceCriteria())
                .param("sr", v.sourceRefsJson()).param("ra", v.rationale()).param("cn", v.changeNote())
                .param("by", v.createdBy()).param("as", v.agentSessionId()).param("at", ts(v.createdAt())).update();
    }

    public List<VersionRow> versions(UUID requirementId) {
        return jdbc.sql("SELECT * FROM requirement_versions WHERE requirement_id = :r ORDER BY version_no DESC")
                .param("r", requirementId).query((rs, n) -> version(rs, "")).list();
    }

    public Optional<VersionRow> versionById(UUID versionId) {
        return jdbc.sql("SELECT * FROM requirement_versions WHERE id = :id").param("id", versionId)
                .query((rs, n) -> version(rs, "")).optional();
    }

    // Clarification ---------------------------------------------------------------------------------

    private static RoundRow round(ResultSet rs) throws SQLException {
        return new RoundRow(uuid(rs, "id"), uuid(rs, "project_id"), rs.getInt("round_no"), rs.getString("kind"),
                rs.getString("coverage"), uuid(rs, "agent_session_id"), uuid(rs, "created_by"), instant(rs, "created_at"));
    }

    private static QuestionRow question(ResultSet rs) throws SQLException {
        return new QuestionRow(uuid(rs, "id"), uuid(rs, "project_id"), uuid(rs, "round_id"), rs.getString("question_key"),
                rs.getString("related_req_keys"), rs.getString("category"), rs.getString("lens"), rs.getString("text"),
                rs.getString("reason"), rs.getString("impact"), rs.getString("priority"), rs.getString("suggested_answers"),
                uuid(rs, "parent_question_id"), uuid(rs, "duplicate_of_id"), rs.getString("status"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static AnswerRow answer(ResultSet rs) throws SQLException {
        return new AnswerRow(uuid(rs, "id"), uuid(rs, "question_id"), rs.getString("answer_text"),
                rs.getString("selected_options"), rs.getBoolean("as_assumption"), rs.getBoolean("final"),
                uuid(rs, "answered_by"), instant(rs, "created_at"));
    }

    public Optional<RoundRow> roundForSession(UUID sessionId, String kind) {
        return jdbc.sql("SELECT * FROM clarification_rounds WHERE agent_session_id = :s AND kind = :k").param("s", sessionId)
                .param("k", kind).query((rs, n) -> round(rs)).optional();
    }

    public List<RoundRow> rounds(UUID projectId) {
        return jdbc.sql("SELECT * FROM clarification_rounds WHERE project_id = :p ORDER BY round_no").param("p", projectId)
                .query((rs, n) -> round(rs)).list();
    }

    public void insertRound(RoundRow r) {
        int no = jdbc.sql("SELECT COALESCE(max(round_no), 0) + 1 FROM clarification_rounds WHERE project_id = :p")
                .param("p", r.projectId()).query(Integer.class).single();
        jdbc.sql("INSERT INTO clarification_rounds (id, project_id, round_no, kind, coverage, agent_session_id, created_by,"
                        + " created_at) VALUES (:id, :p, :n, :k, CAST(:c AS jsonb), :s, :by, :at)")
                .param("id", r.id()).param("p", r.projectId()).param("n", no).param("k", r.kind())
                .param("c", r.coverageJson()).param("s", r.agentSessionId()).param("by", r.createdBy())
                .param("at", ts(r.createdAt())).update();
    }

    public List<QuestionRow> questions(UUID projectId) {
        return jdbc.sql("SELECT * FROM clarification_questions WHERE project_id = :p ORDER BY created_at, question_key")
                .param("p", projectId).query((rs, n) -> question(rs)).list();
    }

    public Optional<QuestionRow> question(UUID questionId) {
        return jdbc.sql("SELECT * FROM clarification_questions WHERE id = :id").param("id", questionId)
                .query((rs, n) -> question(rs)).optional();
    }

    public Optional<QuestionRow> questionByKey(UUID projectId, String key) {
        return jdbc.sql("SELECT * FROM clarification_questions WHERE project_id = :p AND question_key = :k")
                .param("p", projectId).param("k", key).query((rs, n) -> question(rs)).optional();
    }

    public Optional<QuestionRow> lockQuestion(UUID questionId) {
        return jdbc.sql("SELECT * FROM clarification_questions WHERE id = :id FOR UPDATE").param("id", questionId)
                .query((rs, n) -> question(rs)).optional();
    }

    public Optional<UUID> projectOfQuestion(UUID questionId) {
        return jdbc.sql("SELECT project_id FROM clarification_questions WHERE id = :id").param("id", questionId)
                .query(UUID.class).optional();
    }

    public void insertQuestion(QuestionRow q) {
        jdbc.sql("""
                        INSERT INTO clarification_questions (id, project_id, round_id, question_key, related_req_keys, category,
                            lens, text, reason, impact, priority, suggested_answers, parent_question_id, duplicate_of_id, status,
                            created_at, updated_at)
                        VALUES (:id, :p, :r, :k, CAST(:rr AS jsonb), :c, :l, :t, :re, :im, :pr, CAST(:sa AS jsonb), :pa, :du,
                            :st, :at, :at)
                        """)
                .param("id", q.id()).param("p", q.projectId()).param("r", q.roundId()).param("k", q.questionKey())
                .param("rr", q.relatedReqKeysJson()).param("c", q.category()).param("l", q.lens()).param("t", q.text())
                .param("re", q.reason()).param("im", q.impact()).param("pr", q.priority())
                .param("sa", q.suggestedAnswersJson()).param("pa", q.parentQuestionId()).param("du", q.duplicateOfId())
                .param("st", q.status()).param("at", ts(q.createdAt())).update();
    }

    public void setQuestionStatus(UUID questionId, String status, Instant at) {
        jdbc.sql("UPDATE clarification_questions SET status = :s, updated_at = :at WHERE id = :id").param("s", status)
                .param("at", ts(at)).param("id", questionId).update();
    }

    public void insertAnswer(AnswerRow a) {
        jdbc.sql("INSERT INTO clarification_answers (id, question_id, answer_text, selected_options, as_assumption, final,"
                        + " answered_by, created_at) VALUES (:id, :q, :t, CAST(:o AS jsonb), :as, :f, :by, :at)")
                .param("id", a.id()).param("q", a.questionId()).param("t", a.answerText()).param("o", a.selectedOptionsJson())
                .param("as", a.asAssumption()).param("f", a.finalAnswer()).param("by", a.answeredBy())
                .param("at", ts(a.createdAt())).update();
    }

    public Optional<AnswerRow> latestAnswer(UUID questionId) {
        return jdbc.sql("SELECT * FROM clarification_answers WHERE question_id = :q ORDER BY created_at DESC, id LIMIT 1")
                .param("q", questionId).query((rs, n) -> answer(rs)).optional();
    }

    public long openMandatory(UUID projectId) {
        return jdbc.sql("SELECT count(*) FROM clarification_questions WHERE project_id = :p AND status = 'OPEN'"
                        + " AND priority = 'MANDATORY'")
                .param("p", projectId).query(Long.class).single();
    }

    // Registers -------------------------------------------------------------------------------------

    private static RegisterRow register(ResultSet rs) throws SQLException {
        return new RegisterRow(uuid(rs, "id"), uuid(rs, "project_id"), rs.getString("register"), rs.getString("entry_key"),
                rs.getString("text"), rs.getString("attributes"), rs.getString("source"), uuid(rs, "question_id"),
                uuid(rs, "created_by"), instant(rs, "created_at"));
    }

    public List<RegisterRow> registers(UUID projectId, @Nullable String register) {
        return jdbc.sql("SELECT * FROM register_entries WHERE project_id = :p AND (CAST(:r AS text) IS NULL OR register = :r)"
                        + " ORDER BY register, entry_key")
                .param("p", projectId).param("r", register).query((rs, n) -> register(rs)).list();
    }

    public void insertRegister(RegisterRow r) {
        jdbc.sql("INSERT INTO register_entries (id, project_id, register, entry_key, text, attributes, source, question_id,"
                        + " created_by, created_at) VALUES (:id, :p, :r, :k, :t, CAST(:a AS jsonb), :s, :q, :by, :at)")
                .param("id", r.id()).param("p", r.projectId()).param("r", r.register()).param("k", r.entryKey())
                .param("t", r.text()).param("a", r.attributesJson()).param("s", r.source()).param("q", r.questionId())
                .param("by", r.createdBy()).param("at", ts(r.createdAt())).update();
    }

    // Baselines -------------------------------------------------------------------------------------

    private static BaselineRow baseline(ResultSet rs) throws SQLException {
        return new BaselineRow(uuid(rs, "id"), uuid(rs, "project_id"), rs.getInt("baseline_no"), rs.getString("status"),
                rs.getString("content_hash"), rs.getString("registers_snapshot"), rs.getString("summary"),
                uuid(rs, "approval_id"), uuid(rs, "change_request_id"), uuid(rs, "created_by"), instant(rs, "created_at"),
                instant(rs, "decided_at"));
    }

    public List<BaselineRow> baselines(UUID projectId) {
        return jdbc.sql("SELECT * FROM requirement_baselines WHERE project_id = :p ORDER BY baseline_no DESC")
                .param("p", projectId).query((rs, n) -> baseline(rs)).list();
    }

    public Optional<BaselineRow> baseline(UUID baselineId) {
        return jdbc.sql("SELECT * FROM requirement_baselines WHERE id = :id").param("id", baselineId)
                .query((rs, n) -> baseline(rs)).optional();
    }

    public Optional<BaselineRow> lockBaseline(UUID baselineId) {
        return jdbc.sql("SELECT * FROM requirement_baselines WHERE id = :id FOR UPDATE").param("id", baselineId)
                .query((rs, n) -> baseline(rs)).optional();
    }

    public Optional<UUID> projectOfBaseline(UUID baselineId) {
        return jdbc.sql("SELECT project_id FROM requirement_baselines WHERE id = :id").param("id", baselineId)
                .query(UUID.class).optional();
    }

    public int nextBaselineNo(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(max(baseline_no), 0) + 1 FROM requirement_baselines WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
    }

    public void insertBaseline(BaselineRow b) {
        jdbc.sql("""
                        INSERT INTO requirement_baselines (id, project_id, baseline_no, status, content_hash, registers_snapshot,
                            summary, approval_id, change_request_id, created_by, created_at, decided_at)
                        VALUES (:id, :p, :n, :s, :h, CAST(:r AS jsonb), :su, :a, :cr, :by, :at, :d)
                        """)
                .param("id", b.id()).param("p", b.projectId()).param("n", b.baselineNo()).param("s", b.status())
                .param("h", b.contentHash()).param("r", b.registersJson()).param("su", b.summary())
                .param("a", b.approvalId()).param("cr", b.changeRequestId()).param("by", b.createdBy())
                .param("at", ts(b.createdAt())).param("d", ts(b.decidedAt(), true)).update();
    }

    public void setBaselineStatus(UUID baselineId, String status, @Nullable UUID approvalId, @Nullable Instant decidedAt) {
        jdbc.sql("UPDATE requirement_baselines SET status = :s, approval_id = COALESCE(:a, approval_id),"
                        + " decided_at = COALESCE(:d, decided_at) WHERE id = :id")
                .param("s", status).param("a", approvalId).param("d", ts(decidedAt, true)).param("id", baselineId).update();
    }

    public void supersedeApproved(UUID projectId, UUID except) {
        jdbc.sql("UPDATE requirement_baselines SET status = 'SUPERSEDED' WHERE project_id = :p AND status = 'APPROVED'"
                        + " AND id <> :e")
                .param("p", projectId).param("e", except).update();
    }

    public void insertBaselineItem(UUID baselineId, UUID versionId, String reqKey) {
        jdbc.sql("INSERT INTO baseline_items (baseline_id, requirement_version_id, req_key) VALUES (:b, :v, :k)")
                .param("b", baselineId).param("v", versionId).param("k", reqKey).update();
    }

    /** Baseline items with their (immutable) versions, ordered by key. */
    public List<VersionRow> baselineVersions(UUID baselineId) {
        return jdbc.sql("SELECT v.* FROM baseline_items i JOIN requirement_versions v ON v.id = i.requirement_version_id"
                        + " WHERE i.baseline_id = :b ORDER BY i.req_key")
                .param("b", baselineId).query((rs, n) -> version(rs, "")).list();
    }

    public record BaselineEntry(String reqKey, VersionRow version) {}

    public List<BaselineEntry> baselineEntries(UUID baselineId) {
        return jdbc.sql("SELECT i.req_key AS item_key, v.* FROM baseline_items i"
                        + " JOIN requirement_versions v ON v.id = i.requirement_version_id WHERE i.baseline_id = :b ORDER BY i.req_key")
                .param("b", baselineId).query((rs, n) -> new BaselineEntry(rs.getString("item_key"), version(rs, ""))).list();
    }

    public List<String> baselineKeys(UUID baselineId) {
        return jdbc.sql("SELECT req_key FROM baseline_items WHERE baseline_id = :b ORDER BY req_key").param("b", baselineId)
                .query(String.class).list();
    }

    // Change requests -------------------------------------------------------------------------------

    private static ChangeRequestRow changeRequest(ResultSet rs) throws SQLException {
        int to = rs.getInt("baseline_to");
        Integer baselineTo = rs.wasNull() ? null : to;
        return new ChangeRequestRow(uuid(rs, "id"), uuid(rs, "project_id"), rs.getString("cr_key"), rs.getString("title"),
                rs.getString("description"), rs.getString("changes"), rs.getString("status"), rs.getString("content_hash"),
                uuid(rs, "approval_id"), rs.getInt("baseline_from"), baselineTo, uuid(rs, "created_by"),
                instant(rs, "created_at"), instant(rs, "decided_at"));
    }

    public List<ChangeRequestRow> changeRequests(UUID projectId) {
        return jdbc.sql("SELECT * FROM change_requests WHERE project_id = :p ORDER BY created_at DESC").param("p", projectId)
                .query((rs, n) -> changeRequest(rs)).list();
    }

    public Optional<ChangeRequestRow> changeRequest(UUID id) {
        return jdbc.sql("SELECT * FROM change_requests WHERE id = :id").param("id", id).query((rs, n) -> changeRequest(rs))
                .optional();
    }

    public Optional<ChangeRequestRow> lockChangeRequest(UUID id) {
        return jdbc.sql("SELECT * FROM change_requests WHERE id = :id FOR UPDATE").param("id", id)
                .query((rs, n) -> changeRequest(rs)).optional();
    }

    public void insertChangeRequest(ChangeRequestRow c) {
        jdbc.sql("""
                        INSERT INTO change_requests (id, project_id, cr_key, title, description, changes, status, content_hash,
                            approval_id, baseline_from, created_by, created_at)
                        VALUES (:id, :p, :k, :t, :d, CAST(:c AS jsonb), :s, :h, :a, :bf, :by, :at)
                        """)
                .param("id", c.id()).param("p", c.projectId()).param("k", c.crKey()).param("t", c.title())
                .param("d", c.description()).param("c", c.changesJson()).param("s", c.status()).param("h", c.contentHash())
                .param("a", c.approvalId()).param("bf", c.baselineFrom()).param("by", c.createdBy())
                .param("at", ts(c.createdAt())).update();
    }

    public void setChangeRequest(UUID id, String status, @Nullable UUID approvalId, @Nullable Integer baselineTo,
            @Nullable Instant decidedAt) {
        jdbc.sql("UPDATE change_requests SET status = :s, approval_id = COALESCE(:a, approval_id),"
                        + " baseline_to = COALESCE(:bt, baseline_to), decided_at = COALESCE(:d, decided_at) WHERE id = :id")
                .param("s", status).param("a", approvalId).param("bt", baselineTo).param("d", ts(decidedAt, true))
                .param("id", id).update();
    }
}
