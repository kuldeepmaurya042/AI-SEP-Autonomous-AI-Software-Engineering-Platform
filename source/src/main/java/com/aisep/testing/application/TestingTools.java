package com.aisep.testing.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.shared.AisepException;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import com.aisep.testing.infrastructure.JdbcTestStore.ExecutionRow;
import com.aisep.testing.infrastructure.JdbcTestStore.TestRunRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Tester agent's tools (SDD 6.4): read the test design, write test assets, submit cases and
 * manual procedures, run suites in the sandbox and record AI heuristic usability reviews. Results
 * of runs reach the model only as the platform recorded them from the reports (BR-30); the agent
 * has no tool that sets a status.
 */
@Component
class TestingTools implements ToolProvider {

    private static final String CASE_SCHEMA = """
            {"type":"object","properties":{
              "key":{"type":"string","description":"Existing case key (TC-0001) for a new version; omit for a new case"},
              "title":{"type":"string"},
              "requirementKeys":{"type":"array","items":{"type":"string"}},
              "category":{"type":"string","enum":["POSITIVE","NEGATIVE","BOUNDARY","API","INTEGRATION","E2E","REGRESSION",
                "PERFORMANCE","LOAD","STRESS","ENDURANCE","SCALABILITY","RELIABILITY","RECOVERY","COMPATIBILITY","USABILITY"]},
              "objective":{"type":"string"},"preconditions":{"type":"string"},"environment":{"type":"string"},
              "testData":{"type":"string"},"steps":{"type":"array","items":{"type":"string"}},"expected":{"type":"string"},
              "executionMode":{"type":"string","enum":["AUTOMATED","MANUAL","AI_HEURISTIC"]},
              "automationRef":{"type":"string","description":"Test asset path of the script (k6 scripts for performance cases)"},
              "tags":{"type":"array","items":{"type":"string"}},
              "nfrTarget":{"type":"object","properties":{"requirementKey":{"type":"string"},
                "metric":{"type":"string","enum":["response_time_p95_ms","response_time_p99_ms","response_time_avg_ms",
                  "response_time_max_ms","error_rate_percent","throughput_rps"]},
                "operator":{"type":"string","enum":["<","<=",">",">="]},"value":{"type":"number"}},
                "required":["requirementKey","metric","operator","value"]},
              "changeNote":{"type":"string"}},
             "required":["title","requirementKeys","category","objective","steps","expected","executionMode"]}""";

    private final TestService tests;
    private final TestAssetService assets;
    private final TestRunService runs;
    private final CoverageService coverage;
    private final JsonMapper json;
    private final com.aisep.execution.api.SandboxRuns sandbox;

    private @Nullable String sandboxRun(UUID runId) {
        String detail = sandbox.run(runId).map(r -> r.outcome() + (r.exitCode() == null ? "" : " (exit " + r.exitCode() + ")")
                + ": " + r.detail()).orElse(null);
        try (java.io.InputStream in = sandbox.openEvidence(runId, "output.log")) {
            byte[] all = in.readAllBytes();
            int from = Math.max(0, all.length - 6000);
            return detail + "\nEnd of the output (services and checks):\n"
                    + new String(all, from, all.length - from, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException | AisepException e) {
            return detail;
        }
    }

    TestingTools(TestService tests, TestAssetService assets, TestRunService runs, CoverageService coverage, JsonMapper json,
            com.aisep.execution.api.SandboxRuns sandbox) {
        this.sandbox = sandbox;
        this.tests = tests;
        this.assets = assets;
        this.runs = runs;
        this.coverage = coverage;
        this.json = json;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("read_tests", "Reads the test design and results: part 'cases' (all cases with their latest result), "
                        + "'case' (one case with versions and executions; give key), 'plans', 'suites', 'assets' (paths), 'asset' "
                        + "(content; give path), 'coverage' (requirement coverage) or 'runs' (recent suite runs).", """
                        {"type":"object","properties":{"part":{"type":"string","enum":["cases","case","plans","suites","assets",
                         "asset","coverage","runs"]},"key":{"type":"string"},"path":{"type":"string"}},"required":["part"]}""",
                        Operation.TEST_READ, Set.of()),
                new Tool("write_test_asset", "Writes a test script or data file into the project's test-assets area (versioned "
                        + "in AI-SEP, not in the repository). Runs see the assets read-only under /workspace/tests. Name each "
                        + "test with its case tag, e.g. AISEP-TC-0001, so its result can be recorded.", """
                        {"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"},
                         "changeNote":{"type":"string"},"delete":{"type":"boolean"}},"required":["path"]}""",
                        Operation.TEST_DESIGN, Set.of()),
                new Tool("submit_test_cases", "Submits test cases derived from the approved baseline (new cases or new versions). "
                        + "The whole batch is checked first and nothing is saved if any case is invalid.",
                        "{\"type\":\"object\",\"properties\":{\"planKey\":{\"type\":\"string\"},\"cases\":{\"type\":\"array\","
                                + "\"items\":" + CASE_SCHEMA + "}},\"required\":[\"cases\"]}",
                        Operation.TEST_DESIGN, Set.of()),
                new Tool("record_manual_procedure", "Records a manual test procedure for a person with Tester capability to "
                        + "execute and record (the agent cannot record its result).", CASE_SCHEMA, Operation.TEST_DESIGN, Set.of()),
                new Tool("run_test_suite", "Runs a test suite in the isolated sandbox and waits for the results the platform "
                        + "reads from the reports. Give 'suite' (TS-01) or 'tags' with a 'runner' (PROJECT_COMMANDS, PYTEST, "
                        + "PLAYWRIGHT, K6) and optionally an 'environment' descriptor asset.", """
                        {"type":"object","properties":{"suite":{"type":"string"},"tags":{"type":"array","items":{"type":"string"}},
                         "runner":{"type":"string","enum":["PROJECT_COMMANDS","PYTEST","PLAYWRIGHT","K6"]},
                         "environment":{"type":"string"}}}""",
                        Operation.TEST_EXECUTE, Set.of()),
                new Tool("deploy_test_environment", "Starts the test environment described by a descriptor asset (for "
                        + "example test-environment.yaml) in the sandbox, waits until every service is ready, requests the base "
                        + "URL once and removes it again; returns what happened, including the services' output. Records no "
                        + "test results.", """
                        {"type":"object","properties":{"environment":{"type":"string"}},"required":["environment"]}""",
                        Operation.TEST_ENV_DEPLOY, Set.of()),
                new Tool("submit_heuristic_review", "Records an AI heuristic usability review of an AI_HEURISTIC case. It is "
                        + "labelled AI-HEURISTIC and never passes or fails a test.", """
                        {"type":"object","properties":{"caseKey":{"type":"string"},"observations":{"type":"string"},
                         "verdict":{"type":"string","enum":["CONCERNS","NO_CONCERNS"]}},
                         "required":["caseKey","observations","verdict"]}""",
                        Operation.TEST_DESIGN, Set.of()));
    }

    private TestService.CaseInput caseInput(JsonNode c, @Nullable String forcedMode) {
        List<String> keys = new ArrayList<>();
        c.path("requirementKeys").forEach(k -> keys.add(k.asString()));
        List<String> steps = new ArrayList<>();
        c.path("steps").forEach(k -> steps.add(k.asString()));
        List<String> tags = new ArrayList<>();
        c.path("tags").forEach(k -> tags.add(k.asString()));
        TestService.Target target = null;
        JsonNode t = c.path("nfrTarget");
        if (t.isObject()) {
            target = new TestService.Target(t.path("requirementKey").asString(""), t.path("metric").asString(""),
                    t.path("operator").asString(""), t.path("value").isNumber() ? t.path("value").decimalValue()
                            : new BigDecimal(t.path("value").asString("0")));
        }
        return new TestService.CaseInput(opt(c, "key"), c.path("title").asString(""), keys, c.path("category").asString(""),
                c.path("objective").asString(""), opt(c, "preconditions"), opt(c, "environment"), opt(c, "testData"), steps,
                c.path("expected").asString(""), forcedMode != null ? forcedMode : c.path("executionMode").asString(""),
                opt(c, "automationRef"), tags, target, opt(c, "changeNote"));
    }

    private static @Nullable String opt(JsonNode n, String field) {
        return n.path(field).isString() && !n.path(field).asString().isBlank() ? n.path(field).asString() : null;
    }

    @Override
    public Result execute(Invocation inv) {
        JsonNode in;
        try {
            in = json.readTree(inv.inputJson());
        } catch (RuntimeException e) {
            return Result.error("The input is not valid JSON.");
        }
        try {
            return switch (inv.toolKey()) {
                case "read_tests" -> read(inv, in);
                case "write_test_asset" -> {
                    String path = in.path("path").asString("");
                    if (in.path("delete").asBoolean(false)) {
                        assets.delete(inv.userId(), inv.projectId(), path, inv.sessionId());
                        yield Result.platform("Deleted " + path + " (history kept).");
                    }
                    int v = assets.write(inv.userId(), inv.projectId(), path, in.path("content").asString(""),
                            opt(in, "changeNote"), inv.sessionId());
                    yield Result.platform("Saved " + path + " as version " + v + ".");
                }
                case "submit_test_cases" -> {
                    List<TestService.CaseInput> cases = new ArrayList<>();
                    in.path("cases").forEach(c -> cases.add(caseInput(c, null)));
                    List<String> saved = tests.submitCases(inv.userId(), inv.projectId(), opt(in, "planKey"), cases, inv.sessionId());
                    yield Result.platform("Saved: " + String.join(", ", saved) + ".");
                }
                case "record_manual_procedure" -> {
                    List<String> saved = tests.submitCases(inv.userId(), inv.projectId(), null, List.of(caseInput(in, "MANUAL")),
                            inv.sessionId());
                    yield Result.platform("Manual procedure saved as " + saved.get(0) + "; a person with Tester capability "
                            + "executes it and records the result.");
                }
                case "run_test_suite" -> {
                    List<String> tags = new ArrayList<>();
                    in.path("tags").forEach(t -> tags.add(t.asString()));
                    String purpose = switch (inv.role()) {
                        case "TESTER" -> "TEST_STAGE";
                        case "SECURITY_TESTER" -> "SECURITY_STAGE";
                        default -> "DEVELOPER";
                    };
                    TestRunService.SuiteRunStarted s = runs.runSuite(inv.userId(), inv.projectId(), opt(in, "suite"), tags,
                            opt(in, "runner"), opt(in, "environment"), purpose, inv.sessionId(), inv.jobId(),
                            "tool:" + inv.sessionId() + ":" + UUID.randomUUID());
                    yield Result.started(s.jobId(), "Suite run started for " + String.join(", ", s.cases()) + ".");
                }
                case "deploy_test_environment" -> {
                    String purpose = "SECURITY_TESTER".equals(inv.role()) ? "SECURITY_STAGE" : "TEST_STAGE";
                    TestRunService.SuiteRunStarted s = runs.checkEnvironment(inv.userId(), inv.projectId(),
                            in.path("environment").asString(""), purpose, inv.sessionId(), inv.jobId(),
                            "tool:" + inv.sessionId() + ":" + UUID.randomUUID());
                    yield Result.started(s.jobId(), "Test environment check started.");
                }
                case "submit_heuristic_review" -> {
                    tests.recordHeuristic(inv.userId(), inv.projectId(), in.path("caseKey").asString(""),
                            in.path("observations").asString(""), in.path("verdict").asString(""), inv.sessionId(), inv.jobId());
                    yield Result.platform("Heuristic review recorded for " + in.path("caseKey").asString("")
                            + ", labelled AI-HEURISTIC (no pass or fail).");
                }
                default -> Result.error("Unknown tool " + inv.toolKey());
            };
        } catch (TestService.CasesRejected e) {
            return Result.error(e.getMessage());
        } catch (AisepException e) {
            return Result.error("Not done: " + e.getMessage());
        }
    }

    private Result read(Invocation inv, JsonNode in) {
        UUID project = inv.projectId();
        String part = in.path("part").asString("");
        return switch (part) {
            case "cases" -> {
                Map<UUID, ExecutionRow> latest = tests.latestResults(project);
                StringBuilder sb = new StringBuilder();
                for (CurrentCase c : tests.cases(project)) {
                    ExecutionRow e = latest.get(c.testCase().id());
                    sb.append(c.testCase().caseKey()).append(" v").append(c.version().versionNo()).append(" [")
                            .append(c.version().category()).append(", ").append(c.version().executionMode()).append(", ")
                            .append(c.testCase().status()).append("] ").append(c.version().title()).append(" — requirements ")
                            .append(c.version().requirementKeysJson()).append(", tags ").append(c.version().tagsJson())
                            .append(", latest: ").append(e == null ? "none" : e.status() + " (" + e.label() + ")").append('\n');
                }
                yield Result.data(sb.isEmpty() ? "No test cases yet." : sb.toString(), "test cases", "cases",
                        Set.of(ContentScope.REQ_DOCS));
            }
            case "case" -> {
                CurrentCase c = tests.cases(project).stream().filter(x -> x.testCase().caseKey().equals(in.path("key").asString("")))
                        .findFirst().orElse(null);
                if (c == null) {
                    yield Result.error("No test case " + in.path("key").asString(""));
                }
                StringBuilder sb = new StringBuilder(json.writeValueAsString(c.version())).append("\nExecutions:\n");
                for (ExecutionRow e : tests.executions(c.testCase().id())) {
                    sb.append(e.executedAt()).append(" execution ").append(e.id()).append(' ').append(e.status()).append(' ').append(e.label()).append(' ')
                            .append(e.environment()).append(": ").append(e.actual().length() > 1500 ? e.actual().substring(0, 1500)
                                    + "…" : e.actual()).append('\n');
                }
                yield Result.data(sb.toString(), "test case", c.testCase().caseKey(), Set.of(ContentScope.REQ_DOCS));
            }
            case "plans" -> Result.platform(json.writeValueAsString(tests.plans(project)));
            case "suites" -> Result.platform(json.writeValueAsString(tests.suites(project)));
            case "assets" -> {
                StringBuilder sb = new StringBuilder();
                assets.current(project).forEach(a -> sb.append(a.path()).append(" v").append(a.versionNo()).append(" (")
                        .append(a.sizeBytes()).append(" bytes)\n"));
                yield Result.platform(sb.isEmpty() ? "No test assets yet." : sb.toString());
            }
            case "asset" -> Result.data(assets.read(project, in.path("path").asString(""), null), "test asset",
                    in.path("path").asString(""), Set.of(ContentScope.SOURCE_CODE));
            case "coverage" -> Result.data(json.writeValueAsString(coverage.coverage(project)), "coverage", "coverage",
                    Set.of(ContentScope.REQ_DOCS));
            case "runs" -> Result.platform(json.writeValueAsString(runs.runs(project).stream().map(r -> Map.of("id", r.id(),
                    "runner", r.runner(), "status", r.status(), "summary", r.summaryJson() == null ? "" : r.summaryJson(),
                    "createdAt", r.createdAt())).toList()));
            default -> Result.error("Unknown part " + part);
        };
    }

    @Override
    public Result childFinished(Invocation inv, UUID childJobId, String status, @Nullable String resultJson) {
        TestRunRow run = runs.runByJob(childJobId).orElse(null);
        if (run == null) {
            return Result.error("The suite run job ended with status " + status + " and left no test run.");
        }
        if ("ENVIRONMENT_CHECK".equals(run.runner())) {
            var info = sandboxRun(run.sandboxRunId());
            return new Result("Environment check: " + run.summaryJson() + (info == null ? "" : "\nRun detail: " + info), false,
                    true, "sandbox", "run " + run.sandboxRunId(), Set.of(ContentScope.SOURCE_CODE), null);
        }
        if (!"INGESTED".equals(run.status())) {
            return Result.error("The suite run ended with status " + status + " before its results were recorded.");
        }
        StringBuilder sb = new StringBuilder("Results recorded by the platform from the run's reports: ")
                .append(run.summaryJson()).append('\n');
        for (ExecutionRow e : runs.executionsOfRun(run.id())) {
            String caseKey = tests.testCase(e.caseId()).testCase().caseKey();
            sb.append(caseKey).append(e.environment().isBlank() ? "" : " [" + e.environment() + "]").append(": ")
                    .append(e.status()).append(e.nfrResult() == null ? "" : " (" + e.nfrResult() + ")").append(" — ")
                    .append(e.actual().length() > 800 ? e.actual().substring(0, 800) + "…" : e.actual()).append('\n');
        }
        return new Result(sb.toString(), false, true, "test results", "test run " + run.id(), Set.of(ContentScope.SOURCE_CODE),
                null);
    }
}
