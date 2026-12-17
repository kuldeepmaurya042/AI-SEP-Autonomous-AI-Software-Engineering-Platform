package com.aisep.testing.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.domain.NfrTarget;
import com.aisep.testing.domain.TestCategory;
import com.aisep.testing.infrastructure.JdbcTestStore;
import com.aisep.testing.infrastructure.JdbcTestStore.CaseVersionRow;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import com.aisep.testing.infrastructure.JdbcTestStore.ExecutionRow;
import com.aisep.testing.infrastructure.JdbcTestStore.PlanRow;
import com.aisep.testing.infrastructure.JdbcTestStore.SuiteRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test plans, cases, suites and the results people and the AI heuristic review record (FR-TST-001..005,
 * -011, -014, -015). Cases cite requirements of the approved baseline; every change is a new version.
 * Pass and Fail are set here only by a person holding TESTER (HUMAN-EXECUTED); automated results come
 * from report evidence ({@link TestRunService}); AI heuristic reviews never carry Pass or Fail.
 */
@Service
public class TestService {

    /** A case as submitted by the Tester agent or a person; {@code key} null creates a new case. */
    public record CaseInput(@Nullable String key, String title, List<String> requirementKeys, String category, String objective,
            @Nullable String preconditions, @Nullable String environment, @Nullable String testData, List<String> steps,
            String expected, String executionMode, @Nullable String automationRef, @Nullable List<String> tags,
            @Nullable Target nfrTarget, @Nullable String changeNote) {}

    public record Target(String requirementKey, String metric, String operator, BigDecimal value) {}

    /** Thrown when a batch of cases is refused; nothing of the batch is saved. */
    public static final class CasesRejected extends com.aisep.shared.AisepException {
        private static final long serialVersionUID = 1L;
        private final transient List<String> reasons;

        public CasesRejected(List<String> reasons) {
            super("CASES_REJECTED", org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT,
                    "Test cases not saved: " + String.join(" ", reasons));
            this.reasons = List.copyOf(reasons);
        }

        public List<String> reasons() {
            return reasons;
        }
    }

    static final Set<String> RUNNERS = Set.of("PROJECT_COMMANDS", "PYTEST", "PLAYWRIGHT", "K6");
    static final Set<String> MANUAL_STATUSES = Set.of("PASS", "FAIL", "BLOCKED", "NOT_RUN");
    private static final Pattern TAG = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");
    private static final Pattern REQ_KEY = Pattern.compile("[A-Z]{1,6}-\\d{1,6}");
    static final int MAX_BATCH = 100;

    private final JdbcTestStore store;
    private final BaselineQuery baselines;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    TestService(JdbcTestStore store, BaselineQuery baselines, AccessDecisions access, AuditRecorder audit, JsonMapper json,
            Clock clock) {
        this.store = store;
        this.baselines = baselines;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    BaselineQuery.ApprovedBaseline baseline(UUID projectId) {
        return baselines.approved(projectId).orElseThrow(() -> new Errors.RuleViolation("NO_BASELINE",
                "Test design starts from the approved requirements baseline; there is none yet."));
    }

    private static String text(@Nullable String s, String field, int max, boolean required) {
        String v = s == null ? "" : s.strip();
        if ((required && v.isEmpty()) || v.length() > max) {
            throw new Errors.BadRequest("INVALID_" + field.toUpperCase(Locale.ROOT).replace(' ', '_'),
                    "Give " + field + " of " + (required ? "1" : "0") + " to " + max + " characters.");
        }
        return v;
    }

    // Plans --------------------------------------------------------------------------------------------

    /** Creates a test plan linked to the approved baseline (FR-TST-001, TEST_DESIGN). */
    @Transactional
    public PlanRow createPlan(UUID actorId, UUID projectId, String title, @Nullable String objective, @Nullable String scope,
            @Nullable UUID sessionId) {
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, projectId));
        BaselineQuery.ApprovedBaseline b = baseline(projectId);
        store.lockProject(projectId);
        PlanRow plan = new PlanRow(Ids.newId(), projectId, String.format("TP-%03d", store.nextPlanNumber(projectId)),
                text(title, "a title", 300, true), text(objective, "an objective", 5000, false),
                text(scope, "a scope", 5000, false), b.id(), b.baselineNo(), b.contentHash(), actorId, sessionId, clock.instant());
        store.insertPlan(plan);
        audit.record(AuditEvent.byUser(actorId, "TEST_PLAN_CREATED", projectId,
                Map.of("plan", plan.planKey(), "baselineNo", b.baselineNo()), AuditEvent.Outcome.SUCCESS));
        return plan;
    }

    // Cases --------------------------------------------------------------------------------------------

    /**
     * Saves a batch of cases (TEST_DESIGN) in {@code planKey}, or in the latest plan, which is created
     * for the current baseline when there is none or it is for an older baseline. Everything is
     * validated first; any problem refuses the whole batch with all reasons.
     */
    @Transactional
    public List<String> submitCases(UUID actorId, UUID projectId, @Nullable String planKey, List<CaseInput> cases,
            @Nullable UUID sessionId) {
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, projectId));
        BaselineQuery.ApprovedBaseline b = baseline(projectId);
        if (cases == null || cases.isEmpty() || cases.size() > MAX_BATCH) {
            throw new CasesRejected(List.of("Submit 1 to " + MAX_BATCH + " cases at a time."));
        }
        store.lockProject(projectId);
        Map<String, BaselineQuery.BaselineRequirement> known = new HashMap<>();
        b.requirements().forEach(r -> known.put(r.key(), r));
        List<String> reasons = new ArrayList<>();
        List<CaseVersionDraft> drafts = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < cases.size(); i++) {
            CaseInput c = cases.get(i);
            String where = c.key() != null && !c.key().isBlank() ? c.key() : "Case " + (i + 1);
            try {
                CaseVersionDraft d = validate(projectId, c, known, where);
                if (d.existingKey() != null && !seen.add(d.existingKey())) {
                    reasons.add(where + " appears twice in the batch.");
                }
                drafts.add(d);
            } catch (Errors.BadRequest e) {
                reasons.add(where + ": " + e.getMessage());
            }
        }
        if (!reasons.isEmpty()) {
            throw new CasesRejected(reasons);
        }
        PlanRow plan = resolvePlan(actorId, projectId, planKey, b, sessionId);
        Instant now = clock.instant();
        int next = store.nextCaseNumber(projectId);
        List<String> keys = new ArrayList<>();
        for (CaseVersionDraft d : drafts) {
            UUID caseId;
            int version;
            String key;
            if (d.existingKey() == null) {
                key = String.format("TC-%04d", next++);
                caseId = Ids.newId();
                store.insertCase(caseId, projectId, key, plan.id(), now);
                version = 1;
            } else {
                CurrentCase existing = store.currentCaseByKey(projectId, d.existingKey()).orElseThrow();
                key = existing.testCase().caseKey();
                caseId = existing.testCase().id();
                version = existing.version().versionNo() + 1;
                if ("RETIRED".equals(existing.testCase().status())) {
                    store.setCaseStatus(caseId, "ACTIVE", now);
                }
            }
            store.insertCaseVersion(new CaseVersionRow(Ids.newId(), caseId, version, d.title(), json.writeValueAsString(d.keys()),
                    d.category().name(), d.objective(), d.preconditions(), d.environment(), d.testData(),
                    json.writeValueAsString(d.steps()), d.expected(), d.mode(), d.automationRef(), json.writeValueAsString(d.tags()),
                    d.target() == null ? null : json.writeValueAsString(d.target()), d.note(), actorId, sessionId, now));
            keys.add(key + " v" + version);
        }
        audit.record(AuditEvent.byUser(actorId, "TEST_CASES_SAVED", projectId, Map.of("cases", keys, "plan", plan.planKey()),
                AuditEvent.Outcome.SUCCESS));
        return keys;
    }

    private record CaseVersionDraft(@Nullable String existingKey, String title, List<String> keys, TestCategory category,
            String objective, String preconditions, String environment, String testData, List<String> steps, String expected,
            String mode, @Nullable String automationRef, List<String> tags, @Nullable NfrTarget target, String note) {}

    private CaseVersionDraft validate(UUID projectId, CaseInput c, Map<String, BaselineQuery.BaselineRequirement> known,
            String where) {
        String existing = null;
        if (c.key() != null && !c.key().isBlank()) {
            existing = c.key().strip();
            if (store.currentCaseByKey(projectId, existing).isEmpty()) {
                throw new Errors.BadRequest("UNKNOWN_CASE", existing + " is not a test case of this project; leave key empty "
                        + "for a new case.");
            }
        }
        TestCategory category;
        try {
            category = TestCategory.valueOf(c.category() == null ? "" : c.category().strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_CATEGORY", "the category must be one of " + List.of(TestCategory.values()) + ".");
        }
        List<String> keys = new ArrayList<>(new LinkedHashSet<>(c.requirementKeys() == null ? List.of() : c.requirementKeys()));
        if (keys.isEmpty()) {
            throw new Errors.BadRequest("REQUIREMENT_REQUIRED", "cite at least one requirement of the approved baseline.");
        }
        for (String k : keys) {
            if (!REQ_KEY.matcher(k).matches() || !known.containsKey(k)) {
                throw new Errors.BadRequest("UNKNOWN_REQUIREMENT", k + " is not a requirement of the approved baseline.");
            }
        }
        List<String> steps = new ArrayList<>();
        for (String s : c.steps() == null ? List.<String>of() : c.steps()) {
            String step = s == null ? "" : s.strip();
            if (!step.isEmpty()) {
                steps.add(text(step, "each step", 2000, true));
            }
        }
        if (steps.isEmpty() || steps.size() > 50) {
            throw new Errors.BadRequest("STEPS_REQUIRED", "give 1 to 50 steps.");
        }
        String mode = c.executionMode() == null ? "" : c.executionMode().strip().toUpperCase(Locale.ROOT);
        if (!Set.of("AUTOMATED", "MANUAL", "AI_HEURISTIC").contains(mode)) {
            throw new Errors.BadRequest("INVALID_MODE", "the execution mode must be AUTOMATED, MANUAL or AI_HEURISTIC.");
        }
        if ("AI_HEURISTIC".equals(mode) && category != TestCategory.USABILITY) {
            throw new Errors.BadRequest("HEURISTIC_USABILITY_ONLY", "AI heuristic reviews are for USABILITY cases only (ISS-11).");
        }
        String ref = null;
        if (c.automationRef() != null && !c.automationRef().isBlank()) {
            ref = TestAssetService.validPath(c.automationRef());
        }
        List<String> tags = new ArrayList<>(new LinkedHashSet<>(c.tags() == null ? List.of() : c.tags()));
        for (String t : tags) {
            if (!TAG.matcher(t).matches()) {
                throw new Errors.BadRequest("INVALID_TAG", "tags are lower-case letters, digits and hyphens: " + t);
            }
        }
        if (tags.size() > 20) {
            throw new Errors.BadRequest("TOO_MANY_TAGS", "at most 20 tags.");
        }
        NfrTarget target = null;
        if (c.nfrTarget() != null) {
            if (!category.measured()) {
                throw new Errors.BadRequest("TARGET_NOT_MEASURED", "a target belongs to a performance, load, stress, endurance or "
                        + "scalability case.");
            }
            Target t = c.nfrTarget();
            try {
                target = new NfrTarget(t.requirementKey(), t.metric(), t.operator(), t.value());
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new Errors.BadRequest("INVALID_TARGET", "the target is invalid: " + e.getMessage());
            }
            BaselineQuery.BaselineRequirement r = known.get(target.requirementKey());
            if (r == null || !"NON_FUNCTIONAL".equals(r.type())) {
                throw new Errors.BadRequest("TARGET_REQUIREMENT", "the target must come from a non-functional requirement of the "
                        + "approved baseline; " + target.requirementKey() + " is not one.");
            }
            if (!target.statedIn(r.text() + " " + r.acceptanceCriteria())) {
                throw new Errors.BadRequest("TARGET_NOT_STATED", "the target value " + target.value().toPlainString()
                        + " does not appear in " + r.key() + "; targets come from the requirement, not from the test.");
            }
            if (!keys.contains(target.requirementKey())) {
                keys.add(target.requirementKey());
            }
        }
        return new CaseVersionDraft(existing, text(c.title(), "a title", 300, true), keys, category,
                text(c.objective(), "an objective", 5000, true), text(c.preconditions(), "preconditions", 5000, false),
                text(c.environment(), "an environment", 1000, false), text(c.testData(), "test data", 5000, false), steps,
                text(c.expected(), "the expected result", 5000, true), mode, ref, tags, target,
                text(c.changeNote(), "a change note", 1000, false));
    }

    private PlanRow resolvePlan(UUID actorId, UUID projectId, @Nullable String planKey, BaselineQuery.ApprovedBaseline b,
            @Nullable UUID sessionId) {
        if (planKey != null && !planKey.isBlank()) {
            return store.planByKey(projectId, planKey.strip()).orElseThrow(() -> new CasesRejected(List.of(planKey
                    + " is not a test plan of this project.")));
        }
        List<PlanRow> plans = store.plans(projectId);
        PlanRow latest = plans.isEmpty() ? null : plans.get(plans.size() - 1);
        if (latest != null && latest.baselineId().equals(b.id())) {
            return latest;
        }
        PlanRow plan = new PlanRow(Ids.newId(), projectId, String.format("TP-%03d", store.nextPlanNumber(projectId)),
                "Test plan for baseline " + b.baselineNo(), "", "", b.id(), b.baselineNo(), b.contentHash(), actorId, sessionId,
                clock.instant());
        store.insertPlan(plan);
        return plan;
    }

    @Transactional
    public void retire(UUID actorId, UUID caseId) {
        CurrentCase c = store.currentCase(caseId).orElseThrow(() -> new Errors.NotFound("The test case"));
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, c.testCase().projectId()));
        store.setCaseStatus(caseId, "RETIRED", clock.instant());
        audit.record(AuditEvent.byUser(actorId, "TEST_CASE_RETIRED", c.testCase().projectId(),
                Map.of("case", c.testCase().caseKey()), AuditEvent.Outcome.SUCCESS));
    }

    // Suites -------------------------------------------------------------------------------------------

    /** Creates ({@code key} null) or changes a tagged suite (FR-TST-011, TEST_DESIGN). */
    @Transactional
    public SuiteRow saveSuite(UUID actorId, UUID projectId, @Nullable String key, String name, List<String> tags, String runner,
            @Nullable String environmentAsset, @Nullable UUID sessionId) {
        return saveSuite(actorId, projectId, key, name, tags, runner, environmentAsset, sessionId, null);
    }

    /** As above; {@code expectedVersion}, when given, must be the suite's current version (NFR-REL-04). */
    @Transactional
    public SuiteRow saveSuite(UUID actorId, UUID projectId, @Nullable String key, String name, List<String> tags, String runner,
            @Nullable String environmentAsset, @Nullable UUID sessionId, @Nullable Integer expectedVersion) {
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, projectId));
        String n = text(name, "a name", 200, true);
        List<String> t = new ArrayList<>(new LinkedHashSet<>(tags == null ? List.of() : tags));
        if (t.isEmpty() || t.size() > 20 || t.stream().anyMatch(x -> !TAG.matcher(x).matches())) {
            throw new Errors.BadRequest("INVALID_TAGS", "A suite selects cases by 1 to 20 tags (lower-case letters, digits, hyphens).");
        }
        String r = runner == null ? "" : runner.strip().toUpperCase(Locale.ROOT);
        if (!RUNNERS.contains(r)) {
            throw new Errors.BadRequest("INVALID_RUNNER", "The runner must be one of " + RUNNERS + ".");
        }
        String env = environmentAsset == null || environmentAsset.isBlank() ? null : TestAssetService.validPath(environmentAsset);
        store.lockProject(projectId);
        Instant now = clock.instant();
        SuiteRow saved;
        if (key == null || key.isBlank()) {
            saved = new SuiteRow(Ids.newId(), projectId, String.format("TS-%02d", store.nextSuiteNumber(projectId)), n,
                    json.writeValueAsString(t), r, env, actorId, sessionId, now, now, 1);
            store.insertSuite(saved);
        } else {
            SuiteRow existing = store.suiteByKey(projectId, key.strip()).orElseThrow(() -> new Errors.NotFound("The test suite"));
            if (expectedVersion != null && existing.version() != expectedVersion) {
                throw new Errors.Conflict("STALE_VERSION", "Suite " + existing.suiteKey() + " was changed by someone else since you opened it. Reload it and apply your change again.");
            }
            store.updateSuite(existing.id(), n, json.writeValueAsString(t), r, env, now);
            saved = store.suite(existing.id()).orElseThrow();
        }
        audit.record(AuditEvent.byUser(actorId, "TEST_SUITE_SAVED", projectId, Map.of("suite", saved.suiteKey()),
                AuditEvent.Outcome.SUCCESS));
        return saved;
    }

    // Results by people and the heuristic review -------------------------------------------------------

    /** A person's result (FR-TST-005, -015): TEST_MANUAL_RECORD, labelled HUMAN-EXECUTED with the recording user. */
    @Transactional
    public ExecutionRow recordManual(UUID actorId, UUID caseId, String status, @Nullable String actual,
            @Nullable String environment, @Nullable String commitSha) {
        return recordManual(actorId, caseId, status, actual, environment, commitSha, null);
    }

    /**
     * Records a person's result. With {@code corrects}, it is a correction of an earlier person's result
     * for the same case (DATA-10): the earlier record is never changed; the new one names it, and each
     * result is corrected at most once (a later correction corrects the correction).
     */
    @Transactional
    public ExecutionRow recordManual(UUID actorId, UUID caseId, String status, @Nullable String actual,
            @Nullable String environment, @Nullable String commitSha, @Nullable UUID corrects) {
        CurrentCase c = store.currentCase(caseId).orElseThrow(() -> new Errors.NotFound("The test case"));
        UUID projectId = c.testCase().projectId();
        access.require(AccessRequest.of(actorId, Operation.TEST_MANUAL_RECORD, projectId));
        String s = status == null ? "" : status.strip().toUpperCase(Locale.ROOT);
        if (!MANUAL_STATUSES.contains(s)) {
            throw new Errors.BadRequest("INVALID_STATUS", "The status must be PASS, FAIL, BLOCKED or NOT_RUN.");
        }
        if ("RETIRED".equals(c.testCase().status())) {
            throw new Errors.RuleViolation("CASE_RETIRED", "The test case is retired.");
        }
        String sha = commitSha == null || commitSha.isBlank() ? null : commitSha.strip();
        if (sha != null && !sha.matches("[0-9a-f]{7,40}(\\+changes)?")) {
            throw new Errors.BadRequest("INVALID_COMMIT", "Give a commit SHA of 7 to 40 hexadecimal characters.");
        }
        if (corrects != null) {
            store.lockProject(projectId);
            ExecutionRow earlier = store.execution(corrects).filter(e -> e.caseId().equals(caseId))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_EXECUTION", "The corrected result is not a result of this test case."));
            if (!"HUMAN-EXECUTED".equals(earlier.label())) {
                throw new Errors.RuleViolation("NOT_CORRECTABLE", "Only a person's result is corrected this way; an automated "
                        + "result comes from its report, so run the case again instead.");
            }
            if (store.correctionOf(corrects).isPresent()) {
                throw new Errors.Conflict("ALREADY_CORRECTED", "That result has already been corrected; correct the latest correction.");
            }
        }
        ExecutionRow row = new ExecutionRow(Ids.newId(), projectId, caseId, c.version().id(), null, null, sha,
                text(environment, "an environment", 500, false), "HUMAN", null, s, "HUMAN-EXECUTED",
                text(actual, "the actual result", 10_000, "FAIL".equals(s) || "BLOCKED".equals(s)), "[]", null, null, "MANUAL",
                actorId, null, clock.instant(), corrects);
        store.insertExecution(row);
        if (corrects != null) {
            audit.record(AuditEvent.byUser(actorId, "TEST_RESULT_CORRECTED", projectId,
                    Map.of("case", c.testCase().caseKey(), "corrects", corrects.toString(), "execution", row.id().toString(),
                            "status", s), AuditEvent.Outcome.SUCCESS));
        }
        audit.record(AuditEvent.byUser(actorId, "TEST_MANUAL_RESULT", projectId,
                Map.of("case", c.testCase().caseKey(), "status", s), AuditEvent.Outcome.SUCCESS));
        return row;
    }

    /**
     * An AI heuristic usability review (FR-TST-014, ISS-11): stored with label AI-HEURISTIC and status
     * NOT_RUN, so it is never counted or shown as a pass or a fail.
     */
    @Transactional
    public ExecutionRow recordHeuristic(UUID actorId, UUID projectId, String caseKey, String observations, String verdict,
            UUID sessionId, @Nullable UUID jobId) {
        access.require(AccessRequest.of(actorId, Operation.TEST_DESIGN, projectId));
        CurrentCase c = store.currentCaseByKey(projectId, caseKey == null ? "" : caseKey.strip())
                .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_CASE", caseKey + " is not a test case of this project."));
        if (!"AI_HEURISTIC".equals(c.version().executionMode())) {
            throw new Errors.BadRequest("NOT_HEURISTIC", caseKey + " is not an AI_HEURISTIC usability case.");
        }
        String v = verdict == null ? "" : verdict.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("CONCERNS", "NO_CONCERNS").contains(v)) {
            throw new Errors.BadRequest("INVALID_VERDICT", "The heuristic verdict is CONCERNS or NO_CONCERNS.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("heuristicVerdict", v);
        ExecutionRow row = new ExecutionRow(Ids.newId(), projectId, c.testCase().id(), c.version().id(), null, null, null,
                "AI heuristic review", "AGENT_JOB", jobId, "NOT_RUN", "AI-HEURISTIC", text(observations, "observations", 20_000, true),
                "[]", json.writeValueAsString(m), null, "TEST_STAGE", actorId, sessionId, clock.instant(), null);
        store.insertExecution(row);
        audit.record(AuditEvent.byUser(actorId, "TEST_HEURISTIC_REVIEW", projectId, Map.of("case", caseKey, "verdict", v),
                AuditEvent.Outcome.SUCCESS));
        return row;
    }

    // Queries ------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<PlanRow> plans(UUID projectId) {
        return store.plans(projectId);
    }

    @Transactional(readOnly = true)
    public List<CurrentCase> cases(UUID projectId) {
        return store.currentCases(projectId);
    }

    /**
     * A person's edit of one case (NFR-REL-04): refused with 409 when the case has a newer version
     * than the one the editor opened.
     */
    @Transactional
    public List<String> updateCase(UUID actorId, UUID caseId, int expectedVersion, CaseInput input) {
        CurrentCase before = testCase(caseId);
        store.lockProject(before.testCase().projectId());
        CurrentCase c = testCase(caseId);
        if (c.testCase().currentVersion() != expectedVersion) {
            throw new Errors.Conflict("STALE_VERSION", "Test case " + c.testCase().caseKey() + " is at version "
                    + c.testCase().currentVersion() + "; you edited version " + expectedVersion + ". Reload it and apply your change again.");
        }
        return submitCases(actorId, c.testCase().projectId(), null, List.of(input), null);
    }

    @Transactional(readOnly = true)
    public CurrentCase testCase(UUID caseId) {
        return store.currentCase(caseId).orElseThrow(() -> new Errors.NotFound("The test case"));
    }

    @Transactional(readOnly = true)
    public List<CaseVersionRow> versions(UUID caseId) {
        return store.caseVersions(caseId);
    }

    @Transactional(readOnly = true)
    public List<ExecutionRow> executions(UUID caseId) {
        return store.executions(caseId);
    }

    @Transactional(readOnly = true)
    public List<SuiteRow> suites(UUID projectId) {
        return store.suites(projectId);
    }

    /** Latest execution per case that can carry a status (AI heuristic reviews never do). */
    @Transactional(readOnly = true)
    public Map<UUID, ExecutionRow> latestResults(UUID projectId) {
        Map<UUID, ExecutionRow> latest = new HashMap<>();
        for (ExecutionRow e : store.projectExecutions(projectId)) {
            if (!"AI-HEURISTIC".equals(e.label())) {
                latest.putIfAbsent(e.caseId(), e);
            }
        }
        return latest;
    }
}
