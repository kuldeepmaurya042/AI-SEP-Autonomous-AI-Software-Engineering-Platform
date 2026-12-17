package com.aisep.orchestration.infrastructure;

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

/** Tables of the orchestration module (migration V202611071100). */
@Repository
public class JdbcOrchestrationStore {

    public record PlanRow(UUID id, UUID projectId, int planVersion, String status, String goal, String summary,
            UUID proposedBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    public record TaskRow(UUID id, UUID projectId, @Nullable UUID planId, String taskKey, String kind, String title,
            String description, String stage, String capability, String status, String requirementKeysJson,
            @Nullable UUID assignedSessionId, @Nullable UUID jobId, int attempts, @Nullable String result, int cycle,
            Instant createdAt, @Nullable Instant startedAt, @Nullable Instant finishedAt) {}

    public record StateRow(UUID projectId, String status, UUID startedBy, Instant startedAt, @Nullable String pauseReason,
            @Nullable UUID pendingApprovalId, @Nullable String pendingCheckpoint, int fixCycles, int nextTaskNo,
            Instant updatedAt) {}

    public record StageRow(String stage, String status, @Nullable String reason, Instant updatedAt) {}

    public record PreflightRow(UUID id, @Nullable UUID planId, String stageResultsJson, UUID createdBy, Instant createdAt,
            @Nullable UUID confirmedBy, @Nullable Instant confirmedAt) {}

    public record ImplementationPlanRow(UUID id, int versionNo, String summary, String itemsJson, String inputsJson,
            UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    public record SummaryRow(UUID id, String contentJson, Instant createdAt) {}

    private final JdbcClient jdbc;

    JdbcOrchestrationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    /** Serialises engine steps per project for the rest of the transaction. */
    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(:k)").param("k", projectId.getMostSignificantBits() ^ projectId.getLeastSignificantBits())
                .query(Object.class).optional();
    }

    // Plans ---------------------------------------------------------------------------------------

    private static PlanRow plan(ResultSet rs, int n) throws SQLException {
        return new PlanRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getInt("plan_version"),
                rs.getString("status"), rs.getString("goal"), rs.getString("summary"), rs.getObject("proposed_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), instant(rs, "created_at"));
    }

    public Optional<PlanRow> activePlan(UUID projectId) {
        return jdbc.sql("SELECT * FROM orchestration_plans WHERE project_id = :p AND status = 'ACTIVE'").param("p", projectId)
                .query(JdbcOrchestrationStore::plan).optional();
    }

    public List<PlanRow> plans(UUID projectId) {
        return jdbc.sql("SELECT * FROM orchestration_plans WHERE project_id = :p ORDER BY plan_version DESC").param("p", projectId)
                .query(JdbcOrchestrationStore::plan).list();
    }

    public int nextPlanVersion(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(plan_version), 0) + 1 FROM orchestration_plans WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
    }

    public void supersedePlans(UUID projectId) {
        jdbc.sql("UPDATE orchestration_plans SET status = 'SUPERSEDED' WHERE project_id = :p AND status = 'ACTIVE'")
                .param("p", projectId).update();
        jdbc.sql("UPDATE project_tasks SET status = 'SUPERSEDED' WHERE project_id = :p AND status = 'PENDING' AND kind = 'WORK'")
                .param("p", projectId).update();
    }

    public void insertPlan(PlanRow p) {
        jdbc.sql("""
                        INSERT INTO orchestration_plans (id, project_id, plan_version, status, goal, summary, proposed_by,
                            agent_session_id, created_at)
                        VALUES (:id, :p, :v, :s, :g, :sum, :by, :sess, :at)
                        """)
                .param("id", p.id()).param("p", p.projectId()).param("v", p.planVersion()).param("s", p.status())
                .param("g", p.goal()).param("sum", p.summary()).param("by", p.proposedBy()).param("sess", p.agentSessionId())
                .param("at", ts(p.createdAt())).update();
    }

    // Tasks ---------------------------------------------------------------------------------------

    private static TaskRow task(ResultSet rs, int n) throws SQLException {
        return new TaskRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("plan_id", UUID.class), rs.getString("task_key"), rs.getString("kind"), rs.getString("title"),
                rs.getString("description"), rs.getString("stage"), rs.getString("capability"), rs.getString("status"),
                rs.getString("requirement_keys"), rs.getObject("assigned_session_id", UUID.class),
                rs.getObject("job_id", UUID.class), rs.getInt("attempts"), rs.getString("result"), rs.getInt("cycle"),
                instant(rs, "created_at"), instant(rs, "started_at"), instant(rs, "finished_at"));
    }

    private static final String TASK_SELECT = """
            SELECT id, project_id, plan_id, task_key, kind, title, description, stage, capability, status,
                   requirement_keys::text AS requirement_keys, assigned_session_id, job_id, attempts, result, cycle,
                   created_at, started_at, finished_at FROM project_tasks
            """;

    public void insertTask(TaskRow t) {
        jdbc.sql("""
                        INSERT INTO project_tasks (id, project_id, plan_id, task_key, kind, title, description, stage, capability,
                            status, requirement_keys, attempts, cycle, created_at)
                        VALUES (:id, :p, :plan, :key, :kind, :title, :d, :stage, :cap, :status, CAST(:keys AS jsonb), 0, :cycle, :at)
                        """)
                .param("id", t.id()).param("p", t.projectId()).param("plan", t.planId()).param("key", t.taskKey())
                .param("kind", t.kind()).param("title", t.title()).param("d", t.description()).param("stage", t.stage())
                .param("cap", t.capability()).param("status", t.status()).param("keys", t.requirementKeysJson())
                .param("cycle", t.cycle()).param("at", ts(t.createdAt())).update();
    }

    public void insertDependency(UUID taskId, UUID dependsOn) {
        jdbc.sql("INSERT INTO task_dependencies (task_id, depends_on_task_id) VALUES (:t, :d) ON CONFLICT DO NOTHING")
                .param("t", taskId).param("d", dependsOn).update();
    }

    public List<TaskRow> tasks(UUID projectId) {
        return jdbc.sql(TASK_SELECT + " WHERE project_id = :p ORDER BY created_at, task_key").param("p", projectId)
                .query(JdbcOrchestrationStore::task).list();
    }

    public Optional<TaskRow> task(UUID projectId, String key) {
        return jdbc.sql(TASK_SELECT + " WHERE project_id = :p AND task_key = :k").param("p", projectId).param("k", key)
                .query(JdbcOrchestrationStore::task).optional();
    }

    public Optional<TaskRow> taskByJob(UUID jobId) {
        return jdbc.sql(TASK_SELECT + " WHERE job_id = :j").param("j", jobId).query(JdbcOrchestrationStore::task).optional();
    }

    public List<UUID[]> dependencies(UUID projectId) {
        return jdbc.sql("""
                        SELECT d.task_id, d.depends_on_task_id FROM task_dependencies d
                        JOIN project_tasks t ON t.id = d.task_id WHERE t.project_id = :p
                        """).param("p", projectId)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).list();
    }

    public void taskStarted(UUID taskId, UUID sessionId, UUID jobId, Instant now) {
        jdbc.sql("""
                        UPDATE project_tasks SET status = 'RUNNING', assigned_session_id = :s, job_id = :j,
                            attempts = attempts + 1, started_at = :now, finished_at = NULL, result = NULL WHERE id = :id
                        """)
                .param("id", taskId).param("s", sessionId).param("j", jobId).param("now", ts(now)).update();
    }

    public void taskFinished(UUID taskId, String status, @Nullable String result, Instant now) {
        jdbc.sql("UPDATE project_tasks SET status = :s, result = :r, finished_at = :now WHERE id = :id")
                .param("id", taskId).param("s", status).param("r", result).param("now", ts(now)).update();
    }

    public void taskRequeued(UUID taskId) {
        jdbc.sql("UPDATE project_tasks SET status = 'PENDING', job_id = NULL WHERE id = :id").param("id", taskId).update();
    }

    public void cancelPendingTasks(UUID projectId, String stage) {
        jdbc.sql("UPDATE project_tasks SET status = 'CANCELLED' WHERE project_id = :p AND stage = :s AND status = 'PENDING'")
                .param("p", projectId).param("s", stage).update();
    }

    // Execution state -----------------------------------------------------------------------------

    private static StateRow state(ResultSet rs, int n) throws SQLException {
        return new StateRow(rs.getObject("project_id", UUID.class), rs.getString("status"), rs.getObject("started_by", UUID.class),
                instant(rs, "started_at"), rs.getString("pause_reason"), rs.getObject("pending_approval_id", UUID.class),
                rs.getString("pending_checkpoint"), rs.getInt("fix_cycles"), rs.getInt("next_task_no"), instant(rs, "updated_at"));
    }

    public Optional<StateRow> state(UUID projectId) {
        return jdbc.sql("SELECT * FROM execution_state WHERE project_id = :p").param("p", projectId)
                .query(JdbcOrchestrationStore::state).optional();
    }

    public List<UUID> runningProjects() {
        return jdbc.sql("SELECT project_id FROM execution_state WHERE status = 'RUNNING'").query(UUID.class).list();
    }

    public void startState(UUID projectId, UUID startedBy, Instant now) {
        jdbc.sql("""
                        INSERT INTO execution_state (project_id, status, started_by, started_at, updated_at)
                        VALUES (:p, 'RUNNING', :by, :now, :now)
                        ON CONFLICT (project_id) DO UPDATE SET status = 'RUNNING', started_by = :by, started_at = :now,
                            pause_reason = NULL, pending_approval_id = NULL, pending_checkpoint = NULL, updated_at = :now
                        """).param("p", projectId).param("by", startedBy).param("now", ts(now)).update();
    }

    public void setState(UUID projectId, String status, @Nullable String reason, Instant now) {
        jdbc.sql("UPDATE execution_state SET status = :s, pause_reason = :r, updated_at = :now WHERE project_id = :p")
                .param("p", projectId).param("s", status).param("r", reason).param("now", ts(now)).update();
    }

    public void setPendingApproval(UUID projectId, @Nullable UUID approvalId, @Nullable String checkpoint, Instant now) {
        jdbc.sql("""
                        UPDATE execution_state SET pending_approval_id = :a, pending_checkpoint = :c,
                            status = CASE WHEN CAST(:a AS UUID) IS NULL THEN status ELSE 'WAITING_APPROVAL' END, updated_at = :now
                        WHERE project_id = :p
                        """).param("p", projectId).param("a", approvalId).param("c", checkpoint).param("now", ts(now)).update();
    }

    public int incrementFixCycles(UUID projectId) {
        return jdbc.sql("UPDATE execution_state SET fix_cycles = fix_cycles + 1 WHERE project_id = :p RETURNING fix_cycles")
                .param("p", projectId).query(Integer.class).optional().orElse(0);
    }

    /** Next task number of the project (T-1, T-2, …); call under the project lock. Keys are never reused. */
    public int nextTaskNo(UUID projectId) {
        return jdbc.sql("""
                        SELECT COALESCE(MAX(CAST(substring(task_key FROM 3) AS INT)), 0) + 1 FROM project_tasks
                        WHERE project_id = :p AND task_key ~ '^T-[0-9]+$'
                        """).param("p", projectId).query(Integer.class).single();
    }

    // Stage statuses ------------------------------------------------------------------------------

    public List<StageRow> stages(UUID projectId) {
        return jdbc.sql("SELECT * FROM stage_statuses WHERE project_id = :p").param("p", projectId)
                .query((rs, n) -> new StageRow(rs.getString("stage"), rs.getString("status"), rs.getString("reason"),
                        instant(rs, "updated_at"))).list();
    }

    public void setStage(UUID projectId, String stage, String status, @Nullable String reason, Instant now) {
        jdbc.sql("""
                        INSERT INTO stage_statuses (project_id, stage, status, reason, updated_at) VALUES (:p, :s, :st, :r, :now)
                        ON CONFLICT (project_id, stage) DO UPDATE SET status = :st, reason = :r, updated_at = :now
                        """).param("p", projectId).param("s", stage).param("st", status).param("r", reason).param("now", ts(now))
                .update();
    }

    // Pre-flight ----------------------------------------------------------------------------------

    public void insertPreflight(UUID id, UUID projectId, @Nullable UUID planId, String resultsJson, UUID by, Instant now,
            boolean confirmed) {
        jdbc.sql("""
                        INSERT INTO preflight_reports (id, project_id, plan_id, stage_results, created_by, created_at, confirmed_by,
                            confirmed_at)
                        VALUES (:id, :p, :plan, CAST(:r AS jsonb), :by, :now, :cby, :cat)
                        """)
                .param("id", id).param("p", projectId).param("plan", planId).param("r", resultsJson).param("by", by)
                .param("now", ts(now)).param("cby", confirmed ? by : null).param("cat", confirmed ? ts(now) : null).update();
    }

    public Optional<PreflightRow> latestConfirmedPreflight(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, plan_id, stage_results::text AS r, created_by, created_at, confirmed_by, confirmed_at
                        FROM preflight_reports WHERE project_id = :p AND confirmed_at IS NOT NULL ORDER BY created_at DESC LIMIT 1
                        """).param("p", projectId)
                .query((rs, n) -> new PreflightRow(rs.getObject("id", UUID.class), rs.getObject("plan_id", UUID.class),
                        rs.getString("r"), rs.getObject("created_by", UUID.class), instant(rs, "created_at"),
                        rs.getObject("confirmed_by", UUID.class), instant(rs, "confirmed_at"))).optional();
    }

    // Implementation plans ------------------------------------------------------------------------

    public int insertImplementationPlan(UUID projectId, String summary, String itemsJson, String inputsJson, UUID by,
            @Nullable UUID sessionId, Instant now) {
        int v = jdbc.sql("SELECT COALESCE(MAX(version_no), 0) + 1 FROM implementation_plans WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
        jdbc.sql("""
                        INSERT INTO implementation_plans (id, project_id, version_no, summary, items, inputs, created_by,
                            agent_session_id, created_at)
                        VALUES (:id, :p, :v, :s, CAST(:items AS jsonb), CAST(:inputs AS jsonb), :by, :sess, :now)
                        """)
                .param("id", UUID.randomUUID()).param("p", projectId).param("v", v).param("s", summary).param("items", itemsJson)
                .param("inputs", inputsJson).param("by", by).param("sess", sessionId).param("now", ts(now)).update();
        return v;
    }

    public Optional<ImplementationPlanRow> latestImplementationPlan(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, version_no, summary, items::text AS items, inputs::text AS inputs, created_by, agent_session_id,
                               created_at FROM implementation_plans WHERE project_id = :p ORDER BY version_no DESC LIMIT 1
                        """).param("p", projectId)
                .query((rs, n) -> new ImplementationPlanRow(rs.getObject("id", UUID.class), rs.getInt("version_no"),
                        rs.getString("summary"), rs.getString("items"), rs.getString("inputs"), rs.getObject("created_by", UUID.class),
                        rs.getObject("agent_session_id", UUID.class), instant(rs, "created_at"))).optional();
    }

    // Delivery summaries --------------------------------------------------------------------------

    public void insertSummary(UUID projectId, String contentJson, Instant now) {
        jdbc.sql("INSERT INTO delivery_summaries (id, project_id, content, created_at) VALUES (:id, :p, CAST(:c AS jsonb), :now)")
                .param("id", UUID.randomUUID()).param("p", projectId).param("c", contentJson).param("now", ts(now)).update();
    }

    public Optional<SummaryRow> latestSummary(UUID projectId) {
        return jdbc.sql("SELECT id, content::text AS c, created_at FROM delivery_summaries WHERE project_id = :p ORDER BY created_at DESC LIMIT 1")
                .param("p", projectId)
                .query((rs, n) -> new SummaryRow(rs.getObject("id", UUID.class), rs.getString("c"), instant(rs, "created_at")))
                .optional();
    }
}
