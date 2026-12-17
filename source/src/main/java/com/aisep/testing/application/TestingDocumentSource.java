package com.aisep.testing.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.documents.spi.DocumentSource;
import com.aisep.testing.domain.TestCategory;
import com.aisep.testing.infrastructure.JdbcTestStore;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import com.aisep.testing.infrastructure.JdbcTestStore.ExecutionRow;
import com.aisep.traceability.spi.TraceSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test records for generated documents and trace links: plans, cases and their specifications,
 * executions with their evidence, the results summary, failures, performance measurements against
 * targets, coverage, suites and AI heuristic observations (kept apart; never test evidence).
 */
@Component
class TestingDocumentSource implements DocumentSource, TraceSource {

    private static final String NO_EXECUTIONS = "No test has been executed.";

    private final JdbcTestStore store;
    private final CoverageService coverage;
    private final JsonMapper json;

    TestingDocumentSource(JdbcTestStore store, CoverageService coverage, JsonMapper json) {
        this.store = store;
        this.coverage = coverage;
        this.json = json;
    }

    @Override
    public Set<String> datasets() {
        return Set.of("testing.plans", "testing.cases", "testing.case_specs", "testing.executions", "testing.summary",
                "testing.failures", "testing.performance", "testing.coverage", "testing.suites", "testing.ai_heuristic");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dataset> dataset(UUID projectId, String name) {
        return Optional.ofNullable(switch (name) {
            case "testing.plans" -> plans(projectId);
            case "testing.cases" -> cases(projectId);
            case "testing.case_specs" -> specs(projectId);
            case "testing.executions" -> executions(projectId);
            case "testing.summary" -> summary(projectId);
            case "testing.failures" -> failures(projectId);
            case "testing.performance" -> performance(projectId);
            case "testing.coverage" -> coverage(projectId);
            case "testing.suites" -> suites(projectId);
            case "testing.ai_heuristic" -> heuristic(projectId);
            default -> null;
        });
    }

    private List<String> list(String jsonArray) {
        List<String> out = new ArrayList<>();
        json.readTree(jsonArray).forEach(n -> out.add(n.isValueNode() ? n.asString("") : n.toString()));
        return out;
    }

    private Dataset plans(UUID projectId) {
        var plans = store.plans(projectId);
        if (plans.isEmpty()) {
            return Dataset.unavailable("testing.plans", "Test plans", "No test plan has been created.");
        }
        List<List<String>> rows = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (var p : plans) {
            rows.add(List.of(p.planKey(), p.title(), String.valueOf(p.baselineNo()), p.createdAt().toString().substring(0, 10)));
            text.append("# ").append(p.planKey()).append(": ").append(p.title()).append("\n\nObjective: ").append(p.objective())
                    .append("\n\nScope: ").append(p.scope()).append("\n\n");
        }
        return Dataset.of("testing.plans", "Test plans", List.of("Plan", "Title", "Baseline", "Created"), rows,
                text.toString().strip(), List.of(), List.of());
    }

    private Map<UUID, ExecutionRow> latest(UUID projectId) {
        Map<UUID, ExecutionRow> out = new HashMap<>();
        for (ExecutionRow e : store.projectExecutions(projectId)) {
            if (!"AI-HEURISTIC".equals(e.label())) {
                out.putIfAbsent(e.caseId(), e);
            }
        }
        return out;
    }

    private Dataset cases(UUID projectId) {
        var cases = store.currentCases(projectId);
        if (cases.isEmpty()) {
            return Dataset.unavailable("testing.cases", "Test cases", "No test case has been designed.");
        }
        Map<UUID, ExecutionRow> latest = latest(projectId);
        List<List<String>> rows = new ArrayList<>();
        for (CurrentCase c : cases) {
            ExecutionRow e = latest.get(c.testCase().id());
            rows.add(List.of(c.testCase().caseKey(), c.version().title(), c.version().category(),
                    String.join(", ", list(c.version().requirementKeysJson())), c.version().executionMode(),
                    c.testCase().status(), c.version().automationRef() == null ? "" : c.version().automationRef(),
                    e == null ? "NOT_RUN" : e.status()));
        }
        return Dataset.table("testing.cases", "Test cases", List.of("Case", "Title", "Category", "Requirements", "Mode", "Status",
                "Automation", "Latest result"), rows, List.of());
    }

    private Dataset specs(UUID projectId) {
        var cases = store.currentCases(projectId);
        if (cases.isEmpty()) {
            return Dataset.unavailable("testing.case_specs", "Test case specifications", "No test case has been designed.");
        }
        StringBuilder text = new StringBuilder();
        for (CurrentCase c : cases) {
            var v = c.version();
            text.append("# ").append(c.testCase().caseKey()).append(": ").append(v.title()).append(" (version ")
                    .append(v.versionNo()).append(")\n\n");
            text.append("- Requirements: ").append(String.join(", ", list(v.requirementKeysJson()))).append('\n');
            text.append("- Category: ").append(v.category()).append("; execution: ").append(v.executionMode()).append('\n');
            text.append("- Environment: ").append(v.environment()).append('\n');
            if (v.automationRef() != null) {
                text.append("- Automation: ").append(v.automationRef()).append('\n');
            }
            if (v.nfrTargetJson() != null) {
                text.append("- Target: ").append(v.nfrTargetJson()).append('\n');
            }
            text.append("\n## Objective\n\n").append(v.objective()).append("\n\n## Preconditions\n\n").append(v.preconditions())
                    .append("\n\n## Test data\n\n").append(v.testData()).append("\n\n## Steps\n\n");
            int i = 0;
            for (String step : list(v.stepsJson())) {
                text.append("- ").append(++i).append(". ").append(step).append('\n');
            }
            text.append("\n## Expected result\n\n").append(v.expected()).append("\n\n");
        }
        return Dataset.text("testing.case_specs", "Test case specifications", text.toString().strip(), List.of());
    }

    private Dataset executions(UUID projectId) {
        List<ExecutionRow> all = store.projectExecutions(projectId);
        if (all.isEmpty()) {
            return Dataset.unavailable("testing.executions", "Test executions", NO_EXECUTIONS);
        }
        Map<UUID, String> keys = caseKeys(projectId);
        List<List<String>> rows = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (ExecutionRow e : all) {
            rows.add(List.of(keys.getOrDefault(e.caseId(), e.caseId().toString()), e.status(), e.label(), e.environment(),
                    e.commitSha() == null ? "" : e.commitSha(), e.executorType(), e.executedAt().toString(),
                    e.sandboxRunId() == null ? "" : e.sandboxRunId().toString()));
            evidence.add("execution:" + e.id());
            if (e.sandboxRunId() != null) {
                evidence.add("run:" + e.sandboxRunId());
            }
        }
        return Dataset.table("testing.executions", "Test executions", List.of("Case", "Status", "Label", "Environment", "Commit",
                "Executor", "Executed at", "Run"), rows, evidence.stream().distinct().toList());
    }

    private Map<UUID, String> caseKeys(UUID projectId) {
        Map<UUID, String> keys = new HashMap<>();
        store.currentCases(projectId).forEach(c -> keys.put(c.testCase().id(), c.testCase().caseKey()));
        return keys;
    }

    @SuppressWarnings("unchecked")
    private Dataset summary(UUID projectId) {
        if (store.projectExecutions(projectId).isEmpty()) {
            return Dataset.unavailable("testing.summary", "Test results summary", NO_EXECUTIONS);
        }
        Map<String, Object> report = coverage.report(projectId);
        Map<String, Integer> functional = (Map<String, Integer>) report.get("functional");
        Map<String, Integer> nonFunctional = (Map<String, Integer>) report.get("nonFunctional");
        Map<String, Integer> byLabel = (Map<String, Integer>) report.get("byLabel");
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("Functional", n(functional, "PASS"), n(functional, "FAIL"), n(functional, "BLOCKED")));
        rows.add(List.of("Non-functional", n(nonFunctional, "PASS"), n(nonFunctional, "FAIL"), n(nonFunctional, "BLOCKED")));
        String text = "Latest result per active test case and environment. Test cases not yet executed: "
                + report.get("casesNotExecuted") + ". Executions by label: automated " + byLabel.get("AUTOMATED")
                + ", human-executed " + byLabel.get("HUMAN-EXECUTED") + ", AI heuristic (not test evidence) "
                + byLabel.get("AI-HEURISTIC") + ".";
        return Dataset.of("testing.summary", "Test results summary", List.of("Tests", "Pass", "Fail", "Blocked"), rows, text,
                List.of(), List.of());
    }

    private static String n(Map<String, Integer> m, String k) {
        return String.valueOf(m.getOrDefault(k, 0));
    }

    @SuppressWarnings("unchecked")
    private Dataset failures(UUID projectId) {
        if (store.projectExecutions(projectId).isEmpty()) {
            return Dataset.unavailable("testing.failures", "Failed and blocked tests", NO_EXECUTIONS);
        }
        List<Map<String, Object>> failing = (List<Map<String, Object>>) coverage.report(projectId).get("failingOrBlocked");
        List<List<String>> rows = failing.stream().map(f -> List.of(s(f.get("case")), s(f.get("title")), s(f.get("status")),
                s(f.get("environment")), s(f.get("label")), s(f.get("actual")), s(f.get("executedAt")))).toList();
        return Dataset.table("testing.failures", "Failed and blocked tests", List.of("Case", "Title", "Status", "Environment",
                "Label", "Actual result", "Executed at"), rows, List.of());
    }

    private static String s(Object o) {
        return o == null ? "" : o instanceof JsonNode n ? (n.isValueNode() ? n.asString("") : n.toString()) : o.toString();
    }

    private Dataset performance(UUID projectId) {
        Map<UUID, String> keys = caseKeys(projectId);
        Map<UUID, CurrentCase> byId = new HashMap<>();
        store.currentCases(projectId).forEach(c -> byId.put(c.testCase().id(), c));
        List<List<String>> rows = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (ExecutionRow e : store.projectExecutions(projectId)) {
            if (e.nfrResult() == null) {
                continue;
            }
            CurrentCase c = byId.get(e.caseId());
            rows.add(List.of(keys.getOrDefault(e.caseId(), ""), c == null ? "" : c.version().title(),
                    c == null || c.version().nfrTargetJson() == null ? "" : c.version().nfrTargetJson(),
                    e.measurementsJson() == null ? "" : e.measurementsJson(), e.nfrResult(), e.executedAt().toString()));
            evidence.add("execution:" + e.id());
        }
        if (rows.isEmpty()) {
            boolean planned = store.currentCases(projectId).stream()
                    .anyMatch(c -> TestCategory.valueOf(c.version().category()).nonFunctional());
            return Dataset.unavailable("testing.performance", "Performance measurements", planned
                    ? "Non-functional test cases exist but no measurement has been recorded."
                    : "No non-functional test case has been designed.");
        }
        return Dataset.table("testing.performance", "Performance measurements", List.of("Case", "Title", "Target", "Measured",
                "Result", "Executed at"), rows, evidence);
    }

    private Dataset coverage(UUID projectId) {
        CoverageService.Coverage c = coverage.coverage(projectId);
        if (c.baselineNo() == null) {
            return Dataset.unavailable("testing.coverage", "Requirements coverage", "There is no approved requirement baseline.");
        }
        List<List<String>> rows = c.rows().stream().map(r -> List.of(r.key(), r.type(), r.status(),
                String.join(", ", r.cases().stream().map(x -> x.key() + " " + (x.latestStatus() == null ? "NOT_RUN"
                        : x.latestStatus())).toList()))).toList();
        String text = c.covered() + " of " + c.requirements() + " requirements of baseline " + c.baselineNo()
                + " have test cases; " + c.passing() + " pass.";
        return Dataset.of("testing.coverage", "Requirements coverage", List.of("Requirement", "Type", "Status", "Test cases"),
                rows, text, List.of(), List.of());
    }

    private Dataset suites(UUID projectId) {
        List<List<String>> rows = store.suites(projectId).stream().map(s -> List.of(s.suiteKey(), s.name(), s.runner(),
                String.join(", ", list(s.tagsJson())), s.environmentAsset() == null ? "" : s.environmentAsset())).toList();
        return Dataset.table("testing.suites", "Test suites", List.of("Suite", "Name", "Runner", "Tags", "Environment"), rows,
                List.of());
    }

    private Dataset heuristic(UUID projectId) {
        Map<UUID, String> keys = caseKeys(projectId);
        List<List<String>> rows = new ArrayList<>();
        for (ExecutionRow e : store.projectExecutions(projectId)) {
            if ("AI-HEURISTIC".equals(e.label())) {
                String verdict = e.measurementsJson() == null ? ""
                        : json.readTree(e.measurementsJson()).path("heuristicVerdict").asString("");
                rows.add(List.of(keys.getOrDefault(e.caseId(), ""), verdict, e.actual(), e.executedAt().toString()));
            }
        }
        return Dataset.table("testing.ai_heuristic", "AI heuristic observations (not test evidence)", List.of("Case", "Verdict",
                "Observations", "Recorded at"), rows, List.of());
    }

    // --- trace links

    @Override
    @Transactional(readOnly = true)
    public List<Link> links(UUID projectId) {
        List<Link> out = new ArrayList<>();
        Map<UUID, String> keys = new HashMap<>();
        for (CurrentCase c : store.currentCases(projectId)) {
            keys.put(c.testCase().id(), c.testCase().caseKey());
            for (String req : list(c.version().requirementKeysJson())) {
                out.add(new Link("TEST_CASE", c.testCase().caseKey(), "REQUIREMENT", req, "VERIFIES", c.version().title()));
            }
        }
        for (ExecutionRow e : store.projectExecutions(projectId)) {
            String id = e.id().toString();
            String key = keys.get(e.caseId());
            if (key != null) {
                out.add(new Link("EXECUTION", id, "TEST_CASE", key, "EXECUTES", e.status()));
            }
            if (e.commitSha() != null) {
                out.add(new Link("EXECUTION", id, "COMMIT", e.commitSha(), "TESTED_AT", ""));
            }
            if (e.sandboxRunId() != null) {
                out.add(new Link("EXECUTION", id, "RUN", e.sandboxRunId().toString(), "EVIDENCED_BY", ""));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Node> nodes(UUID projectId) {
        Map<UUID, ExecutionRow> latest = latest(projectId);
        List<Node> out = new ArrayList<>();
        Map<UUID, String> keys = new HashMap<>();
        for (CurrentCase c : store.currentCases(projectId)) {
            keys.put(c.testCase().id(), c.testCase().caseKey());
            ExecutionRow e = latest.get(c.testCase().id());
            out.add(new Node("TEST_CASE", c.testCase().caseKey(), c.version().title(), e == null ? "NOT_RUN" : e.status()));
        }
        for (ExecutionRow e : store.projectExecutions(projectId)) {
            out.add(new Node("EXECUTION", e.id().toString(), keys.getOrDefault(e.caseId(), ""), e.status()));
        }
        return out;
    }
}
