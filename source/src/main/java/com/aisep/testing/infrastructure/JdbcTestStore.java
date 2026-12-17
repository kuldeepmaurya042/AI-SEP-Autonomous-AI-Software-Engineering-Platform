package com.aisep.testing.infrastructure;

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

/** Test plans, cases, suites, runs, executions and assets (SDD 12.2, testing rows). */
@Repository
public class JdbcTestStore {

    public record PlanRow(UUID id, UUID projectId, String planKey, String title, String objective, String scope, UUID baselineId,
            int baselineNo, String baselineHash, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    public record CaseRow(UUID id, UUID projectId, String caseKey, UUID planId, int currentVersion, String status,
            Instant createdAt, Instant updatedAt) {}

    public record CaseVersionRow(UUID id, UUID caseId, int versionNo, String title, String requirementKeysJson, String category,
            String objective, String preconditions, String environment, String testData, String stepsJson, String expected,
            String executionMode, @Nullable String automationRef, String tagsJson, @Nullable String nfrTargetJson,
            String changeNote, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    /** A case with its current version. */
    public record CurrentCase(CaseRow testCase, CaseVersionRow version) {}

    public record SuiteRow(UUID id, UUID projectId, String suiteKey, String name, String tagsJson, String runner,
            @Nullable String environmentAsset, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt,
            Instant updatedAt, int version) {}

    public record TestRunRow(UUID id, UUID projectId, @Nullable UUID suiteId, UUID sandboxRunId, UUID jobId, String runner,
            String selectedCasesJson, String assetManifestJson, @Nullable String environmentJson, String purpose,
            UUID requestedBy, @Nullable UUID agentSessionId, String status, @Nullable String summaryJson, Instant createdAt,
            @Nullable Instant ingestedAt) {}

    public record ExecutionRow(UUID id, UUID projectId, UUID caseId, UUID caseVersionId, @Nullable UUID testRunId,
            @Nullable UUID sandboxRunId, @Nullable String commitSha, String environment, String executorType,
            @Nullable UUID jobId, String status, String label, String actual, String evidenceJson,
            @Nullable String measurementsJson, @Nullable String nfrResult, String purpose, @Nullable UUID executedBy,
            @Nullable UUID agentSessionId, Instant executedAt, @Nullable UUID corrects) {}

    public record AssetRow(UUID id, UUID projectId, String path, int versionNo, @Nullable String contentPath,
            @Nullable String sha256, long sizeBytes, boolean deleted, String changeNote, UUID createdBy,
            @Nullable UUID agentSessionId, Instant createdAt) {}

    private final JdbcClient jdbc;

    JdbcTestStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    /** Serializes key allocation per project (plan, case and suite keys). */
    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('testing:' || :p, 0))").param("p", projectId.toString())
                .query().singleRow();
    }

    // Plans --------------------------------------------------------------------------------------------

    public int nextPlanNumber(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(CAST(SUBSTRING(plan_key FROM 4) AS INT)), 0) + 1 FROM test_plans WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
    }

    public void insertPlan(PlanRow p) {
        jdbc.sql("""
                        INSERT INTO test_plans (id, project_id, plan_key, title, objective, scope, baseline_id, baseline_no,
                            baseline_hash, created_by, agent_session_id, created_at)
                        VALUES (:id, :p, :k, :t, :o, :s, :b, :bn, :bh, :by, :sess, :at)
                        """)
                .param("id", p.id()).param("p", p.projectId()).param("k", p.planKey()).param("t", p.title())
                .param("o", p.objective()).param("s", p.scope()).param("b", p.baselineId()).param("bn", p.baselineNo())
                .param("bh", p.baselineHash()).param("by", p.createdBy()).param("sess", p.agentSessionId())
                .param("at", ts(p.createdAt())).update();
    }

    private static PlanRow plan(ResultSet rs) throws SQLException {
        return new PlanRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("plan_key"),
                rs.getString("title"), rs.getString("objective"), rs.getString("scope"), rs.getObject("baseline_id", UUID.class),
                rs.getInt("baseline_no"), rs.getString("baseline_hash"), rs.getObject("created_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), rs.getTimestamp("created_at").toInstant());
    }

    public List<PlanRow> plans(UUID projectId) {
        return jdbc.sql("SELECT * FROM test_plans WHERE project_id = :p ORDER BY created_at").param("p", projectId)
                .query((rs, n) -> plan(rs)).list();
    }

    public Optional<PlanRow> plan(UUID planId) {
        return jdbc.sql("SELECT * FROM test_plans WHERE id = :id").param("id", planId).query((rs, n) -> plan(rs)).optional();
    }

    public Optional<PlanRow> planByKey(UUID projectId, String key) {
        return jdbc.sql("SELECT * FROM test_plans WHERE project_id = :p AND plan_key = :k").param("p", projectId).param("k", key)
                .query((rs, n) -> plan(rs)).optional();
    }

    public Optional<UUID> projectOfPlan(UUID planId) {
        return jdbc.sql("SELECT project_id FROM test_plans WHERE id = :id").param("id", planId).query(UUID.class).optional();
    }

    // Cases --------------------------------------------------------------------------------------------

    public int nextCaseNumber(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(CAST(SUBSTRING(case_key FROM 4) AS INT)), 0) + 1 FROM test_cases WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
    }

    public void insertCase(UUID id, UUID projectId, String key, UUID planId, Instant at) {
        jdbc.sql("""
                        INSERT INTO test_cases (id, project_id, case_key, plan_id, current_version, status, created_at, updated_at)
                        VALUES (:id, :p, :k, :plan, 0, 'ACTIVE', :at, :at)
                        """)
                .param("id", id).param("p", projectId).param("k", key).param("plan", planId).param("at", ts(at)).update();
    }

    public void insertCaseVersion(CaseVersionRow v) {
        jdbc.sql("""
                        INSERT INTO test_case_versions (id, case_id, version_no, title, requirement_keys, category, objective,
                            preconditions, environment, test_data, steps, expected, execution_mode, automation_ref, tags,
                            nfr_target, change_note, created_by, agent_session_id, created_at)
                        VALUES (:id, :c, :v, :t, CAST(:rk AS JSONB), :cat, :obj, :pre, :env, :data, CAST(:steps AS JSONB), :exp,
                            :mode, :ref, CAST(:tags AS JSONB), CAST(:nfr AS JSONB), :note, :by, :sess, :at)
                        """)
                .param("id", v.id()).param("c", v.caseId()).param("v", v.versionNo()).param("t", v.title())
                .param("rk", v.requirementKeysJson()).param("cat", v.category()).param("obj", v.objective())
                .param("pre", v.preconditions()).param("env", v.environment()).param("data", v.testData())
                .param("steps", v.stepsJson()).param("exp", v.expected()).param("mode", v.executionMode())
                .param("ref", v.automationRef()).param("tags", v.tagsJson()).param("nfr", v.nfrTargetJson())
                .param("note", v.changeNote()).param("by", v.createdBy()).param("sess", v.agentSessionId())
                .param("at", ts(v.createdAt())).update();
        jdbc.sql("UPDATE test_cases SET current_version = :v, updated_at = :at WHERE id = :c").param("v", v.versionNo())
                .param("at", ts(v.createdAt())).param("c", v.caseId()).update();
    }

    public void setCaseStatus(UUID caseId, String status, Instant at) {
        jdbc.sql("UPDATE test_cases SET status = :s, updated_at = :at WHERE id = :c").param("s", status).param("at", ts(at))
                .param("c", caseId).update();
    }

    private static CaseRow caseRow(ResultSet rs, String prefix) throws SQLException {
        return new CaseRow(rs.getObject(prefix + "id", UUID.class), rs.getObject(prefix + "project_id", UUID.class),
                rs.getString(prefix + "case_key"), rs.getObject(prefix + "plan_id", UUID.class),
                rs.getInt(prefix + "current_version"), rs.getString(prefix + "status"),
                rs.getTimestamp(prefix + "created_at").toInstant(), rs.getTimestamp(prefix + "updated_at").toInstant());
    }

    private static CaseVersionRow version(ResultSet rs) throws SQLException {
        return new CaseVersionRow(rs.getObject("v_id", UUID.class), rs.getObject("case_id", UUID.class), rs.getInt("version_no"),
                rs.getString("title"), rs.getString("requirement_keys"), rs.getString("category"), rs.getString("objective"),
                rs.getString("preconditions"), rs.getString("environment"), rs.getString("test_data"), rs.getString("steps"),
                rs.getString("expected"), rs.getString("execution_mode"), rs.getString("automation_ref"), rs.getString("tags"),
                rs.getString("nfr_target"), rs.getString("change_note"), rs.getObject("v_created_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), rs.getTimestamp("v_created_at").toInstant());
    }

    private static final String CURRENT = """
            SELECT c.id AS c_id, c.project_id AS c_project_id, c.case_key AS c_case_key, c.plan_id AS c_plan_id,
                   c.current_version AS c_current_version, c.status AS c_status, c.created_at AS c_created_at,
                   c.updated_at AS c_updated_at, v.id AS v_id, v.case_id, v.version_no, v.title, v.requirement_keys, v.category,
                   v.objective, v.preconditions, v.environment, v.test_data, v.steps, v.expected, v.execution_mode,
                   v.automation_ref, v.tags, v.nfr_target, v.change_note, v.created_by AS v_created_by, v.agent_session_id,
                   v.created_at AS v_created_at
              FROM test_cases c JOIN test_case_versions v ON v.case_id = c.id AND v.version_no = c.current_version
            """;

    public List<CurrentCase> currentCases(UUID projectId) {
        return jdbc.sql(CURRENT + " WHERE c.project_id = :p ORDER BY c.case_key").param("p", projectId)
                .query((rs, n) -> new CurrentCase(caseRow(rs, "c_"), version(rs))).list();
    }

    public Optional<CurrentCase> currentCase(UUID caseId) {
        return jdbc.sql(CURRENT + " WHERE c.id = :id").param("id", caseId)
                .query((rs, n) -> new CurrentCase(caseRow(rs, "c_"), version(rs))).optional();
    }

    public Optional<CurrentCase> currentCaseByKey(UUID projectId, String key) {
        return jdbc.sql(CURRENT + " WHERE c.project_id = :p AND c.case_key = :k").param("p", projectId).param("k", key)
                .query((rs, n) -> new CurrentCase(caseRow(rs, "c_"), version(rs))).optional();
    }

    public List<CaseVersionRow> caseVersions(UUID caseId) {
        return jdbc.sql("""
                        SELECT v.id AS v_id, v.case_id, v.version_no, v.title, v.requirement_keys, v.category, v.objective,
                               v.preconditions, v.environment, v.test_data, v.steps, v.expected, v.execution_mode, v.automation_ref,
                               v.tags, v.nfr_target, v.change_note, v.created_by AS v_created_by, v.agent_session_id,
                               v.created_at AS v_created_at
                          FROM test_case_versions v WHERE v.case_id = :c ORDER BY v.version_no DESC
                        """)
                .param("c", caseId).query((rs, n) -> version(rs)).list();
    }

    public Optional<UUID> projectOfCase(UUID caseId) {
        return jdbc.sql("SELECT project_id FROM test_cases WHERE id = :id").param("id", caseId).query(UUID.class).optional();
    }

    // Suites -------------------------------------------------------------------------------------------

    public int nextSuiteNumber(UUID projectId) {
        return jdbc.sql("SELECT COALESCE(MAX(CAST(SUBSTRING(suite_key FROM 4) AS INT)), 0) + 1 FROM test_suites WHERE project_id = :p")
                .param("p", projectId).query(Integer.class).single();
    }

    public void insertSuite(SuiteRow s) {
        jdbc.sql("""
                        INSERT INTO test_suites (id, project_id, suite_key, name, tags, runner, environment_asset, created_by,
                            agent_session_id, created_at, updated_at)
                        VALUES (:id, :p, :k, :n, CAST(:t AS JSONB), :r, :e, :by, :sess, :at, :at)
                        """)
                .param("id", s.id()).param("p", s.projectId()).param("k", s.suiteKey()).param("n", s.name()).param("t", s.tagsJson())
                .param("r", s.runner()).param("e", s.environmentAsset()).param("by", s.createdBy()).param("sess", s.agentSessionId())
                .param("at", ts(s.createdAt())).update();
    }

    public void updateSuite(UUID id, String name, String tagsJson, String runner, @Nullable String environmentAsset, Instant at) {
        jdbc.sql("""
                        UPDATE test_suites SET name = :n, tags = CAST(:t AS JSONB), runner = :r, environment_asset = :e,
                               updated_at = :at, version = version + 1 WHERE id = :id
                        """)
                .param("n", name).param("t", tagsJson).param("r", runner).param("e", environmentAsset).param("at", ts(at))
                .param("id", id).update();
    }

    private static SuiteRow suite(ResultSet rs) throws SQLException {
        return new SuiteRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("suite_key"),
                rs.getString("name"), rs.getString("tags"), rs.getString("runner"), rs.getString("environment_asset"),
                rs.getObject("created_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getInt("version"));
    }

    public List<SuiteRow> suites(UUID projectId) {
        return jdbc.sql("SELECT * FROM test_suites WHERE project_id = :p ORDER BY suite_key").param("p", projectId)
                .query((rs, n) -> suite(rs)).list();
    }

    public Optional<SuiteRow> suiteByKey(UUID projectId, String key) {
        return jdbc.sql("SELECT * FROM test_suites WHERE project_id = :p AND suite_key = :k").param("p", projectId).param("k", key)
                .query((rs, n) -> suite(rs)).optional();
    }

    public Optional<SuiteRow> suite(UUID id) {
        return jdbc.sql("SELECT * FROM test_suites WHERE id = :id").param("id", id).query((rs, n) -> suite(rs)).optional();
    }

    // Runs ---------------------------------------------------------------------------------------------

    public void insertTestRun(TestRunRow r) {
        jdbc.sql("""
                        INSERT INTO test_runs (id, project_id, suite_id, sandbox_run_id, job_id, runner, selected_cases,
                            asset_manifest, environment, purpose, requested_by, agent_session_id, status, created_at)
                        VALUES (:id, :p, :s, :sr, :j, :r, CAST(:sel AS JSONB), CAST(:am AS JSONB), CAST(:env AS JSONB), :pur, :by,
                            :sess, 'RUNNING', :at)
                        """)
                .param("id", r.id()).param("p", r.projectId()).param("s", r.suiteId()).param("sr", r.sandboxRunId())
                .param("j", r.jobId()).param("r", r.runner()).param("sel", r.selectedCasesJson())
                .param("am", r.assetManifestJson()).param("env", r.environmentJson()).param("pur", r.purpose())
                .param("by", r.requestedBy()).param("sess", r.agentSessionId()).param("at", ts(r.createdAt())).update();
    }

    private static TestRunRow testRun(ResultSet rs) throws SQLException {
        return new TestRunRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("suite_id", UUID.class), rs.getObject("sandbox_run_id", UUID.class), rs.getObject("job_id", UUID.class),
                rs.getString("runner"), rs.getString("selected_cases"), rs.getString("asset_manifest"),
                rs.getString("environment"), rs.getString("purpose"), rs.getObject("requested_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), rs.getString("status"), rs.getString("summary"),
                rs.getTimestamp("created_at").toInstant(), instant(rs, "ingested_at"));
    }

    public Optional<TestRunRow> testRunBySandboxRun(UUID sandboxRunId) {
        return jdbc.sql("SELECT * FROM test_runs WHERE sandbox_run_id = :r").param("r", sandboxRunId).query((rs, n) -> testRun(rs))
                .optional();
    }

    public Optional<TestRunRow> testRunByJob(UUID jobId) {
        return jdbc.sql("SELECT * FROM test_runs WHERE job_id = :j").param("j", jobId).query((rs, n) -> testRun(rs)).optional();
    }

    public Optional<TestRunRow> testRun(UUID id) {
        return jdbc.sql("SELECT * FROM test_runs WHERE id = :id").param("id", id).query((rs, n) -> testRun(rs)).optional();
    }

    public List<TestRunRow> testRuns(UUID projectId, int limit) {
        return jdbc.sql("SELECT * FROM test_runs WHERE project_id = :p ORDER BY created_at DESC LIMIT :l").param("p", projectId)
                .param("l", limit).query((rs, n) -> testRun(rs)).list();
    }

    /** Marks a run ingested once; false when it already was (results are recorded exactly once). */
    public boolean markIngested(UUID id, String summaryJson, Instant at) {
        return jdbc.sql("""
                        UPDATE test_runs SET status = 'INGESTED', summary = CAST(:s AS JSONB), ingested_at = :at
                         WHERE id = :id AND status = 'RUNNING'
                        """)
                .param("s", summaryJson).param("at", ts(at)).param("id", id).update() == 1;
    }

    // Executions ---------------------------------------------------------------------------------------

    public void insertExecution(ExecutionRow e) {
        jdbc.sql("""
                        INSERT INTO test_executions (id, project_id, case_id, case_version_id, test_run_id, sandbox_run_id,
                            commit_sha, environment, executor_type, job_id, status, label, actual, evidence, measurements,
                            nfr_result, purpose, executed_by, agent_session_id, executed_at, corrects)
                        VALUES (:id, :p, :c, :cv, :tr, :sr, :sha, :env, :ex, :j, :st, :lab, :act, CAST(:ev AS JSONB),
                            CAST(:m AS JSONB), :nfr, :pur, :by, :sess, :at, :corrects)
                        """)
                .param("id", e.id()).param("p", e.projectId()).param("c", e.caseId()).param("cv", e.caseVersionId())
                .param("tr", e.testRunId()).param("sr", e.sandboxRunId()).param("sha", e.commitSha())
                .param("env", e.environment()).param("ex", e.executorType()).param("j", e.jobId()).param("st", e.status())
                .param("lab", e.label()).param("act", e.actual()).param("ev", e.evidenceJson()).param("m", e.measurementsJson())
                .param("nfr", e.nfrResult()).param("pur", e.purpose()).param("by", e.executedBy())
                .param("sess", e.agentSessionId()).param("at", ts(e.executedAt())).param("corrects", e.corrects()).update();
    }

    private static ExecutionRow execution(ResultSet rs) throws SQLException {
        return new ExecutionRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("case_id", UUID.class), rs.getObject("case_version_id", UUID.class),
                rs.getObject("test_run_id", UUID.class), rs.getObject("sandbox_run_id", UUID.class), rs.getString("commit_sha"),
                rs.getString("environment"), rs.getString("executor_type"), rs.getObject("job_id", UUID.class),
                rs.getString("status"), rs.getString("label"), rs.getString("actual"), rs.getString("evidence"),
                rs.getString("measurements"), rs.getString("nfr_result"), rs.getString("purpose"),
                rs.getObject("executed_by", UUID.class), rs.getObject("agent_session_id", UUID.class),
                rs.getTimestamp("executed_at").toInstant(), rs.getObject("corrects", UUID.class));
    }

    public Optional<UUID> correctionOf(UUID executionId) {
        return jdbc.sql("SELECT id FROM test_executions WHERE corrects = :e").param("e", executionId).query(UUID.class).optional();
    }

    public Optional<ExecutionRow> execution(UUID id) {
        return jdbc.sql("SELECT * FROM test_executions WHERE id = :id").param("id", id).query((rs, n) -> execution(rs)).optional();
    }

    public List<ExecutionRow> executions(UUID caseId) {
        return jdbc.sql("SELECT * FROM test_executions WHERE case_id = :c ORDER BY executed_at DESC, id").param("c", caseId)
                .query((rs, n) -> execution(rs)).list();
    }

    public List<ExecutionRow> executionsOfRun(UUID testRunId) {
        return jdbc.sql("SELECT * FROM test_executions WHERE test_run_id = :r ORDER BY executed_at, id").param("r", testRunId)
                .query((rs, n) -> execution(rs)).list();
    }

    public List<ExecutionRow> projectExecutions(UUID projectId) {
        return jdbc.sql("SELECT * FROM test_executions WHERE project_id = :p ORDER BY executed_at DESC, id").param("p", projectId)
                .query((rs, n) -> execution(rs)).list();
    }

    // Assets -------------------------------------------------------------------------------------------

    public void insertAsset(AssetRow a) {
        jdbc.sql("""
                        INSERT INTO test_assets (id, project_id, path, version_no, content_path, sha256, size_bytes, deleted,
                            change_note, created_by, agent_session_id, created_at)
                        VALUES (:id, :p, :path, :v, :cp, :sha, :size, :del, :note, :by, :sess, :at)
                        """)
                .param("id", a.id()).param("p", a.projectId()).param("path", a.path()).param("v", a.versionNo())
                .param("cp", a.contentPath()).param("sha", a.sha256()).param("size", a.sizeBytes()).param("del", a.deleted())
                .param("note", a.changeNote()).param("by", a.createdBy()).param("sess", a.agentSessionId())
                .param("at", ts(a.createdAt())).update();
    }

    private static AssetRow asset(ResultSet rs) throws SQLException {
        return new AssetRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("path"),
                rs.getInt("version_no"), rs.getString("content_path"), rs.getString("sha256"), rs.getLong("size_bytes"),
                rs.getBoolean("deleted"), rs.getString("change_note"), rs.getObject("created_by", UUID.class),
                rs.getObject("agent_session_id", UUID.class), rs.getTimestamp("created_at").toInstant());
    }

    /** The latest version of every path that is not deleted. */
    public List<AssetRow> currentAssets(UUID projectId) {
        return jdbc.sql("""
                        SELECT * FROM (SELECT DISTINCT ON (path) * FROM test_assets WHERE project_id = :p
                                        ORDER BY path, version_no DESC) a
                         WHERE NOT deleted ORDER BY path
                        """)
                .param("p", projectId).query((rs, n) -> asset(rs)).list();
    }

    public Optional<AssetRow> latestAsset(UUID projectId, String path) {
        return jdbc.sql("SELECT * FROM test_assets WHERE project_id = :p AND path = :path ORDER BY version_no DESC LIMIT 1")
                .param("p", projectId).param("path", path).query((rs, n) -> asset(rs)).optional();
    }

    public Optional<AssetRow> asset(UUID projectId, String path, int version) {
        return jdbc.sql("SELECT * FROM test_assets WHERE project_id = :p AND path = :path AND version_no = :v")
                .param("p", projectId).param("path", path).param("v", version).query((rs, n) -> asset(rs)).optional();
    }

    public List<AssetRow> assetHistory(UUID projectId, String path) {
        return jdbc.sql("SELECT * FROM test_assets WHERE project_id = :p AND path = :path ORDER BY version_no DESC")
                .param("p", projectId).param("path", path).query((rs, n) -> asset(rs)).list();
    }

    public Optional<UUID> projectOfSuite(UUID suiteId) {
        return jdbc.sql("SELECT project_id FROM test_suites WHERE id = :id").param("id", suiteId).query(UUID.class).optional();
    }
}
