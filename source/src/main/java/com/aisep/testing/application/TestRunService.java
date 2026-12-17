package com.aisep.testing.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.api.ServiceSpec;
import com.aisep.execution.spi.RunInputs;
import com.aisep.execution.spi.RunObserver;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.domain.CaseTags;
import com.aisep.testing.domain.NfrTarget;
import com.aisep.testing.domain.ParsedResult;
import com.aisep.testing.domain.ReportParsers;
import com.aisep.testing.domain.TestCategory;
import com.aisep.testing.domain.TestEnvironmentDescriptor;
import com.aisep.testing.infrastructure.JdbcTestStore;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import com.aisep.testing.infrastructure.JdbcTestStore.ExecutionRow;
import com.aisep.testing.infrastructure.JdbcTestStore.SuiteRow;
import com.aisep.testing.infrastructure.JdbcTestStore.TestRunRow;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Automated test runs (FR-TST-004..008, -011, BR-30, BR-31; SDD 11.1). A suite resolves its tagged
 * cases, the platform writes the runner commands (a model never chooses them), the sandbox runs
 * them with a frozen snapshot of the test assets and, when the suite names one, an isolated test
 * environment. When the run's evidence is stored, the reports are parsed and one execution is
 * recorded per case and environment: Pass and Fail only from the reports, Blocked when the run or
 * its environment did not let the tests run, Not Run when a selected case has no result.
 */
@Service
public class TestRunService implements RunInputs, RunObserver, com.aisep.testing.api.TestEnvironments {

    /** Browsers a compatibility case must run on (FR-TST-008). */
    static final List<String> BROWSERS = List.of("chromium", "firefox", "webkit");

    public record SuiteRunStarted(UUID testRunId, UUID sandboxRunId, UUID jobId, List<String> cases) {}

    public record Selected(String caseId, String versionId, String key, String category, @Nullable String automationRef,
            @Nullable String target) {}

    private final JdbcTestStore store;
    private final TestAssetService assets;
    private final SandboxRuns sandbox;
    private final ProjectDirectory projects;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    TestRunService(JdbcTestStore store, TestAssetService assets, SandboxRuns sandbox, ProjectDirectory projects,
            AccessDecisions access, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.assets = assets;
        this.sandbox = sandbox;
        this.projects = projects;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // Starting ---------------------------------------------------------------------------------------

    /**
     * Runs a named suite, or an ad-hoc tagged set when {@code suiteKey} is null (TEST_EXECUTE). For a
     * Tester agent the run is a child job of its session and its purpose is TEST_STAGE.
     */
    @Transactional
    public SuiteRunStarted runSuite(UUID actorId, UUID projectId, @Nullable String suiteKey, @Nullable List<String> tags,
            @Nullable String runner, @Nullable String environmentAsset, String purpose, @Nullable UUID sessionId,
            @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        access.require(AccessRequest.of(actorId, Operation.TEST_EXECUTE, projectId));
        SuiteRow suite = null;
        List<String> selectTags;
        String run;
        String envAsset;
        if (suiteKey != null && !suiteKey.isBlank()) {
            suite = store.suiteByKey(projectId, suiteKey.strip()).orElseThrow(() -> new Errors.BadRequest("UNKNOWN_SUITE",
                    suiteKey + " is not a test suite of this project."));
            selectTags = List.of(json.readValue(suite.tagsJson(), String[].class));
            run = suite.runner();
            envAsset = suite.environmentAsset();
        } else {
            selectTags = tags == null ? List.of() : List.copyOf(new LinkedHashSet<>(tags));
            run = runner == null ? "" : runner.strip().toUpperCase(Locale.ROOT);
            envAsset = environmentAsset == null || environmentAsset.isBlank() ? null : TestAssetService.validPath(environmentAsset);
            if (selectTags.isEmpty()) {
                throw new Errors.BadRequest("TAGS_REQUIRED", "Name a suite, or give the tags of the cases to run.");
            }
            if (!TestService.RUNNERS.contains(run)) {
                throw new Errors.BadRequest("INVALID_RUNNER", "The runner must be one of " + TestService.RUNNERS + ".");
            }
        }
        String runnerName = run;
        List<Selected> selected = new ArrayList<>();
        for (CurrentCase c : store.currentCases(projectId)) {
            if (!"ACTIVE".equals(c.testCase().status()) || !"AUTOMATED".equals(c.version().executionMode())) {
                continue;
            }
            List<String> caseTags = List.of(json.readValue(c.version().tagsJson(), String[].class));
            if (caseTags.stream().noneMatch(selectTags::contains)) {
                continue;
            }
            TestCategory category = TestCategory.valueOf(c.version().category());
            if ("K6".equals(runnerName) && (!category.measured() || c.version().automationRef() == null)) {
                continue;
            }
            selected.add(new Selected(c.testCase().id().toString(), c.version().id().toString(), c.testCase().caseKey(),
                    category.name(), c.version().automationRef(), c.version().nfrTargetJson()));
        }
        if (selected.isEmpty()) {
            throw new Errors.RuleViolation("NO_CASES", "No active automated test case carries the tags " + selectTags
                    + ("K6".equals(runnerName) ? " with a k6 script (automationRef) in a performance category." : "."));
        }
        List<TestAssetService.ManifestEntry> manifest = assets.snapshot(projectId);
        Map<String, Object> environment = null;
        TestEnvironmentDescriptor descriptor = null;
        if (envAsset != null) {
            String yaml;
            try {
                yaml = assets.read(projectId, envAsset, null);
            } catch (Errors.NotFound e) {
                throw new Errors.BadRequest("NO_ENVIRONMENT", "The test environment descriptor " + envAsset + " is not in the "
                        + "test assets.");
            }
            try {
                descriptor = TestEnvironmentDescriptor.parse(yaml);
            } catch (TestEnvironmentDescriptor.InvalidDescriptor e) {
                throw new Errors.BadRequest("INVALID_ENVIRONMENT", envAsset + ": " + e.getMessage());
            }
            environment = environmentJson(envAsset, descriptor);
        }
        List<String> commands = commands(runnerName, projectId, selected, manifest, descriptor);
        String image = switch (runnerName) {
            case "PYTEST" -> "python";
            case "PLAYWRIGHT" -> "playwright";
            case "K6" -> "k6";
            default -> null;
        };
        SandboxRuns.Started started = sandbox.startTestRun(actorId, projectId, image, commands, purpose, sessionId, parentJobId,
                idempotencyKey);
        UUID testRunId = Ids.newId();
        store.insertTestRun(new TestRunRow(testRunId, projectId, suite == null ? null : suite.id(), started.runId(),
                started.jobId(), runnerName, json.writeValueAsString(selected), json.writeValueAsString(manifest),
                environment == null ? null : json.writeValueAsString(environment), purpose, actorId, sessionId, "RUNNING", null,
                clock.instant(), null));
        audit.record(AuditEvent.byUser(actorId, "TEST_SUITE_RUN_STARTED", projectId, Map.of("testRun", testRunId.toString(),
                "suite", suite == null ? "ad hoc " + selectTags : suite.suiteKey(), "cases", selected.size(),
                "runId", started.runId().toString()), AuditEvent.Outcome.SUCCESS));
        return new SuiteRunStarted(testRunId, started.runId(), started.jobId(), selected.stream().map(Selected::key).toList());
    }

    /**
     * Deploys a test environment in the sandbox, waits until every service accepts connections,
     * requests the base URL once and tears it down (TEST_ENV_DEPLOY). Lets the Tester check a
     * descriptor before running suites against it; it records no test results.
     */
    @Transactional
    public SuiteRunStarted checkEnvironment(UUID actorId, UUID projectId, String environmentAsset, String purpose,
            @Nullable UUID sessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        access.require(AccessRequest.of(actorId, Operation.TEST_ENV_DEPLOY, projectId));
        String path = TestAssetService.validPath(environmentAsset);
        String yaml;
        try {
            yaml = assets.read(projectId, path, null);
        } catch (Errors.NotFound e) {
            throw new Errors.BadRequest("NO_ENVIRONMENT", "The test environment descriptor " + path + " is not in the test assets.");
        }
        TestEnvironmentDescriptor descriptor;
        try {
            descriptor = TestEnvironmentDescriptor.parse(yaml);
        } catch (TestEnvironmentDescriptor.InvalidDescriptor e) {
            throw new Errors.BadRequest("INVALID_ENVIRONMENT", path + ": " + e.getMessage());
        }
        Map<String, Object> environment = environmentJson(path, descriptor);
        List<String> commands = new ArrayList<>();
        commands.add("echo 'Test environment ready: " + String.join(", ", descriptor.services().stream()
                .map(TestEnvironmentDescriptor.Service::name).toList()) + "'");
        if (descriptor.baseUrl() != null) {
            commands.add("curl -sS -o /dev/null -w 'GET %{url_effective} -> HTTP %{http_code}\\n' " + quote(descriptor.baseUrl()));
        }
        SandboxRuns.Started started = sandbox.startTestRun(actorId, projectId, null, commands, purpose, sessionId, parentJobId,
                idempotencyKey);
        UUID testRunId = Ids.newId();
        store.insertTestRun(new TestRunRow(testRunId, projectId, null, started.runId(), started.jobId(), "ENVIRONMENT_CHECK",
                "[]", json.writeValueAsString(assets.snapshot(projectId)), json.writeValueAsString(environment), purpose, actorId,
                sessionId, "RUNNING", null, clock.instant(), null));
        audit.record(AuditEvent.byUser(actorId, "TEST_ENVIRONMENT_CHECK_STARTED", projectId, Map.of("environment", path,
                "runId", started.runId().toString()), AuditEvent.Outcome.SUCCESS));
        return new SuiteRunStarted(testRunId, started.runId(), started.jobId(), List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> environmentAssets(UUID projectId) {
        return store.suites(projectId).stream().map(JdbcTestStore.SuiteRow::environmentAsset).filter(java.util.Objects::nonNull)
                .distinct().toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Resolved resolve(UUID projectId, String assetPath) {
        String path = TestAssetService.validPath(assetPath);
        String yaml;
        try {
            yaml = assets.read(projectId, path, null);
        } catch (Errors.NotFound e) {
            throw new Errors.BadRequest("NO_ENVIRONMENT", "The test environment descriptor " + path + " is not in the test assets.");
        }
        TestEnvironmentDescriptor descriptor;
        try {
            descriptor = TestEnvironmentDescriptor.parse(yaml);
        } catch (TestEnvironmentDescriptor.InvalidDescriptor e) {
            throw new Errors.BadRequest("INVALID_ENVIRONMENT", path + ": " + e.getMessage());
        }
        Map<String, Object> env = environmentJson(path, descriptor);
        List<ServiceSpec> services = services(json.readTree(json.writeValueAsString(env)));
        return new Resolved(path, descriptor.baseUrl(), descriptor.services().stream().map(TestEnvironmentDescriptor.Service::name)
                .toList(), services);
    }

    private static List<ServiceSpec> services(JsonNode environment) {
        List<ServiceSpec> services = new ArrayList<>();
        for (JsonNode s : environment.path("services")) {
            List<String> cmds = new ArrayList<>();
            s.path("commands").forEach(c -> cmds.add(c.asString()));
            Map<String, String> env = new LinkedHashMap<>();
            s.path("env").properties().forEach(e -> env.put(e.getKey(), e.getValue().asString()));
            services.add(new ServiceSpec(s.path("name").asString(), s.path("imageDigest").asString(), cmds, env,
                    s.path("port").asInt(), Duration.ofSeconds(s.path("startupTimeoutSeconds").asInt(60)),
                    s.path("profile").asString()));
        }
        return services;
    }

    private Map<String, Object> environmentJson(String asset, TestEnvironmentDescriptor d) {
        List<Map<String, Object>> services = new ArrayList<>();
        for (TestEnvironmentDescriptor.Service s : d.services()) {
            String digest = sandbox.activeImageDigest(s.imageName()).orElseThrow(() -> new Errors.RuleViolation("NO_IMAGE",
                    "Service " + s.name() + " needs the registered image '" + s.imageName() + "' (profile " + s.profile()
                            + "); an administrator registers it."));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", s.name());
            m.put("profile", s.profile());
            m.put("imageDigest", digest);
            m.put("commands", s.commands());
            m.put("env", s.env());
            m.put("port", s.port());
            m.put("startupTimeoutSeconds", s.startupTimeoutSeconds());
            services.add(m);
        }
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("asset", asset);
        env.put("baseUrl", d.baseUrl());
        env.put("services", services);
        return env;
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** The runner's shell commands. They come from the platform; inputs are quoted. */
    List<String> commands(String runner, UUID projectId, List<Selected> selected, List<TestAssetService.ManifestEntry> manifest,
            @Nullable TestEnvironmentDescriptor env) {
        List<String> out = new ArrayList<>();
        out.add("mkdir -p /workspace/reports/junit");
        out.add("cp -a /workspace/src/. /workspace/work/ 2>/dev/null || true; chmod -R u+w /workspace/work");
        out.add("cd /workspace/work");
        if (env != null && env.baseUrl() != null) {
            out.add("export AISEP_BASE_URL=" + quote(env.baseUrl()));
        }
        switch (runner) {
            case "PROJECT_COMMANDS" -> {
                List<String> test = projects.commands(projectId).map(ProjectDirectory.Commands::test).orElse(List.of());
                if (test.isEmpty()) {
                    throw new Errors.RuleViolation("NO_COMMANDS", "Configure test commands in the project settings first.");
                }
                out.add("aisep_collect() { find /workspace/work -type f \\( -path '*/surefire-reports/*.xml' -o -path "
                        + "'*/failsafe-reports/*.xml' -o -path '*/test-results/*.xml' -o -name 'junit*.xml' -o -name 'TEST-*.xml' "
                        + "\\) -exec cp --backup=numbered -t /workspace/reports/junit/ {} + 2>/dev/null || true; }");
                out.add("trap aisep_collect EXIT");
                if (!manifest.isEmpty()) {
                    out.add("cp -a /workspace/tests/. /workspace/work/ && chmod -R u+w /workspace/work");
                }
                out.addAll(test);
            }
            case "PYTEST" -> {
                if (manifest.isEmpty()) {
                    throw new Errors.RuleViolation("NO_ASSETS", "The pytest runner runs the test assets; there are none yet.");
                }
                out.add("export PYTHONPATH=/workspace/work PYTHONDONTWRITEBYTECODE=1");
                out.add("python3 -m pytest /workspace/tests -p no:cacheprovider -o junit_family=xunit2 "
                        + "--junitxml=/workspace/reports/junit/pytest.xml");
            }
            case "PLAYWRIGHT" -> {
                if (manifest.isEmpty()) {
                    throw new Errors.RuleViolation("NO_ASSETS", "The Playwright runner runs the test assets; there are none yet.");
                }
                out.add("mkdir -p /workspace/work/.aisep-pw && cp -a /workspace/tests/. /workspace/work/.aisep-pw/ "
                        + "&& chmod -R u+w /workspace/work/.aisep-pw");
                out.add("cat > /workspace/work/.aisep-pw/aisep.playwright.config.js <<'AISEP_PW'\n"
                        + "const browsers = (process.env.AISEP_BROWSERS || 'chromium,firefox,webkit').split(',');\n"
                        + "module.exports = { testDir: '.', testMatch: /.*\\.(spec|test)\\.(js|mjs|cjs|ts)$/, timeout: 30000,\n"
                        + "  retries: 0, workers: 1, outputDir: '/tmp/pw-results',\n"
                        + "  reporter: [['json', { outputFile: '/workspace/reports/playwright.json' }]],\n"
                        + "  use: { baseURL: process.env.AISEP_BASE_URL, trace: 'off', screenshot: 'off' },\n"
                        + "  projects: browsers.map(b => ({ name: b, use: { browserName: b } })) };\nAISEP_PW");
                out.add("export AISEP_BROWSERS=\"$(cat /etc/aisep-browsers 2>/dev/null || echo chromium,firefox,webkit)\"");
                out.add("cd /workspace/work/.aisep-pw");
                out.add("playwright test --config aisep.playwright.config.js");
            }
            case "K6" -> {
                out.add("mkdir -p /workspace/reports/k6 /workspace/work/.aisep-k6");
                out.add("status=0");
                for (Selected s : selected) {
                    String wrapper = "/workspace/work/.aisep-k6/" + s.key() + ".js";
                    String thresholds = "";
                    if (s.target() != null) {
                        NfrTarget t = json.readValue(s.target(), NfrTarget.class);
                        thresholds = "o.thresholds = " + json.writeValueAsString(Map.of(t.k6Metric(), List.of(t.k6Expression())))
                                + ";\n";
                    }
                    out.add("cat > " + wrapper + " <<'AISEP_K6'\n"
                            + "import * as s from '/workspace/tests/" + s.automationRef() + "';\n"
                            + "const o = Object.assign({}, s.options || {});\n"
                            + "delete o.thresholds;\n" + thresholds
                            + "export const options = o;\n"
                            + "export default s.default;\nAISEP_K6");
                    out.add("k6 run --quiet --no-color --summary-export /workspace/reports/k6/" + CaseTags.tagOf(s.key()) + ".json "
                            + wrapper + " || status=$?");
                }
                out.add("exit $status");
            }
            default -> throw new Errors.BadRequest("INVALID_RUNNER", "Unknown runner " + runner);
        }
        return out;
    }

    // Sandbox inputs ---------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Optional<Inputs> inputsFor(UUID runId) {
        return store.testRunBySandboxRun(runId).map(r -> {
            List<TestAssetService.ManifestEntry> manifest = List.of(json.readValue(r.assetManifestJson(),
                    TestAssetService.ManifestEntry[].class));
            List<ServiceSpec> services = r.environmentJson() == null ? List.of() : services(json.readTree(r.environmentJson()));
            return new Inputs(manifest.isEmpty() ? Map.of() : Map.of("tests", assets.input(manifest)), services);
        });
    }

    // Results from the reports -----------------------------------------------------------------------

    @Override
    @Transactional
    public @Nullable String runFinished(UUID runId) {
        TestRunRow tr = store.testRunBySandboxRun(runId).orElse(null);
        if (tr == null || !"RUNNING".equals(tr.status())) {
            return null;
        }
        SandboxRuns.RunInfo run = sandbox.run(runId).orElseThrow();
        List<Selected> selected = List.of(json.readValue(tr.selectedCasesJson(), Selected[].class));
        List<String> notes = new ArrayList<>();
        Map<String, Map<String, List<ParsedResult>>> byCase = new LinkedHashMap<>();
        boolean ran = "EXITED".equals(run.outcome());
        if ("ENVIRONMENT_CHECK".equals(tr.runner())) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("runOutcome", run.outcome());
            summary.put("exitCode", run.exitCode());
            summary.put("ready", ran);
            store.markIngested(tr.id(), json.writeValueAsString(summary), clock.instant());
            return ran ? "test environment started and answered" : null;
        }
        if (ran) {
            for (ParsedResult r : parse(tr, run, selected, notes)) {
                byCase.computeIfAbsent(r.caseKey(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(r.environment(), k -> new ArrayList<>()).add(r);
            }
        }
        Set<String> selectedKeys = new LinkedHashSet<>();
        selected.forEach(s -> selectedKeys.add(s.key()));
        List<String> foreign = byCase.keySet().stream().filter(k -> !selectedKeys.contains(k)).toList();
        if (!foreign.isEmpty()) {
            notes.add("results for cases outside the run ignored: " + String.join(", ", foreign));
        }
        Map<String, Integer> counts = new LinkedHashMap<>(Map.of("PASS", 0, "FAIL", 0, "BLOCKED", 0, "NOT_RUN", 0));
        Instant now = clock.instant();
        for (Selected s : selected) {
            Map<String, List<ParsedResult>> envs = byCase.getOrDefault(s.key(), Map.of());
            List<Outcome> outcomes = new ArrayList<>();
            if (!ran) {
                outcomes.add(new Outcome("", "BLOCKED", "The tests did not run: " + run.outcome() + " — " + run.detail(), List.of(),
                        null, null));
            } else if (envs.isEmpty()) {
                outcomes.add(new Outcome("", "NOT_RUN", "No result for " + CaseTags.tagOf(s.key()) + " in the reports.", List.of(),
                        null, null));
            } else {
                for (var e : envs.entrySet()) {
                    List<ParsedResult> rs = e.getValue();
                    String status = ReportParsers.combine(rs.stream().map(ParsedResult::status).toList());
                    StringBuilder actual = new StringBuilder();
                    for (ParsedResult r : rs) {
                        actual.append(r.testName()).append(": ").append(r.status())
                                .append(r.message().isBlank() ? "" : " — " + r.message()).append('\n');
                    }
                    ParsedResult first = rs.get(0);
                    String nfr = null;
                    if ("K6".equals(tr.runner())) {
                        nfr = first.thresholdsMet() == null ? "MEASURED_NO_TARGET" : first.thresholdsMet() ? "TARGET_MET"
                                : "TARGET_MISSED";
                    }
                    outcomes.add(new Outcome(e.getKey(), status, actual.toString().strip(),
                            rs.stream().map(ParsedResult::reportFile).distinct().toList(),
                            first.measurements().isEmpty() ? null : first.measurements(), nfr));
                }
                if ("PLAYWRIGHT".equals(tr.runner()) && "COMPATIBILITY".equals(s.category())) {
                    for (String browser : BROWSERS) {
                        if (!envs.containsKey(browser)) {
                            outcomes.add(new Outcome(browser, "BLOCKED", "Not run on " + browser
                                    + ": the browser is not available in the test image.", List.of(), null, null));
                        }
                    }
                }
            }
            for (Outcome o : outcomes) {
                List<Map<String, Object>> evidence = new ArrayList<>();
                for (String file : o.reportFiles()) {
                    sandbox.evidence(runId).stream().filter(ev -> ev.name().equals(file)).findFirst().ifPresent(ev -> evidence.add(
                            Map.of("runId", runId.toString(), "name", ev.name(), "sha256", ev.sha256())));
                }
                evidence.add(Map.of("runId", runId.toString(), "name", "output.log"));
                store.insertExecution(new ExecutionRow(Ids.newId(), tr.projectId(), UUID.fromString(s.caseId()),
                        UUID.fromString(s.versionId()), tr.id(), runId, run.commitSha(), o.environment(), "AGENT_JOB", tr.jobId(),
                        o.status(), "AUTOMATED", o.actual(), json.writeValueAsString(evidence),
                        o.measurements() == null ? null : json.writeValueAsString(o.measurements()), o.nfrResult(), tr.purpose(),
                        tr.requestedBy(), tr.agentSessionId(), now, null));
                counts.merge(o.status(), 1, Integer::sum);
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>(counts);
        summary.put("cases", selected.size());
        summary.put("runOutcome", run.outcome());
        summary.put("commit", run.commitSha());
        summary.put("notes", notes);
        if (!store.markIngested(tr.id(), json.writeValueAsString(summary), now)) {
            throw new IllegalStateException("Results of test run " + tr.id() + " were recorded twice");
        }
        audit.record(new AuditEvent(tr.requestedBy(), AuditEvent.ActorType.SYSTEM, "TEST_RESULTS_RECORDED", tr.projectId(),
                summary, AuditEvent.Outcome.SUCCESS));
        return "test results: " + counts.get("PASS") + " pass, " + counts.get("FAIL") + " fail, " + counts.get("BLOCKED")
                + " blocked, " + counts.get("NOT_RUN") + " not run" + (notes.isEmpty() ? "" : " (" + String.join("; ", notes) + ")");
    }

    private record Outcome(String environment, String status, String actual, List<String> reportFiles,
            @Nullable Map<String, Object> measurements, @Nullable String nfrResult) {}

    private List<ParsedResult> parse(TestRunRow tr, SandboxRuns.RunInfo run, List<Selected> selected, List<String> notes) {
        List<ParsedResult> results = new ArrayList<>();
        for (SandboxRuns.Evidence ev : sandbox.evidence(run.id())) {
            if (!"REPORT".equals(ev.kind())) {
                continue;
            }
            String name = ev.name();
            try (InputStream in = sandbox.openEvidence(run.id(), name)) {
                switch (tr.runner()) {
                    case "PLAYWRIGHT" -> {
                        if (name.equals("reports/playwright.json")) {
                            results.addAll(ReportParsers.playwright(in, name, json));
                        }
                    }
                    case "K6" -> {
                        if (name.startsWith("reports/k6/") && name.endsWith(".json")) {
                            String file = name.substring("reports/k6/".length(), name.length() - ".json".length());
                            Set<String> keys = CaseTags.caseKeys(file);
                            if (keys.size() == 1) {
                                results.add(ReportParsers.k6(in, keys.iterator().next(), name, json));
                            }
                        }
                    }
                    default -> {
                        if (name.startsWith("reports/junit/") && name.matches(".*\\.xml(\\.~\\d+~)?")) {
                            results.addAll(ReportParsers.junit(in, name));
                        }
                    }
                }
            } catch (ReportParsers.UnreadableReport e) {
                notes.add(name + " " + e.getMessage());
            } catch (IOException e) {
                notes.add(name + " could not be read");
            }
        }
        if (results.isEmpty() && !selected.isEmpty()) {
            notes.add("no tagged results in the reports (name each test with its case tag, e.g. "
                    + CaseTags.tagOf(selected.get(0).key()) + ")");
        }
        return results;
    }

    // Queries ----------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<TestRunRow> runs(UUID projectId) {
        return store.testRuns(projectId, 50);
    }

    @Transactional(readOnly = true)
    public Optional<TestRunRow> runByJob(UUID jobId) {
        return store.testRunByJob(jobId);
    }

    @Transactional(readOnly = true)
    public List<ExecutionRow> executionsOfRun(UUID testRunId) {
        return store.executionsOfRun(testRunId);
    }
}
