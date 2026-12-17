package com.aisep.testing;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.execution.DockerTestSupport;
import com.aisep.execution.application.ImageRegistry;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.orchestration.OrchestrationFixture;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.scm.ZipFixtures;
import com.aisep.testsupport.AnthropicSimulator;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Automated test runs in the real Docker sandbox (FR-TST-004..008, -011, FR-EXE-012, BR-30): pytest,
 * Playwright against a static-web test environment, k6 against a python-app environment with a
 * threshold generated from a non-functional requirement, the project's own test commands, an
 * environment that never becomes ready, and the Tester agent running a suite through its tool.
 * Every status below was read by the platform from the runner's report files.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class TestRunsIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("testruns");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
    private static final String MODEL = "tester-model-1";
    private static final AnthropicSimulator SIM = new AnthropicSimulator(API, MODEL);

    static {
        API.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.ai.anthropic-api-key", "sk-ant-test-testruns-000000000000");
        props.put("aisep.ai.base-url", "http://127.0.0.1:" + API.port());
        props.put("aisep.ai.max-retries", "0");
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        API.stop();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired AiCatalogService catalog;
    @Autowired AgentDefinitionService definitions;
    @Autowired OptInService optIns;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired ProjectDirectory projects;
    @Autowired ClarificationService clarification;
    @Autowired Capabilities capabilities;
    @Autowired ImageRegistry images;
    @Autowired JdbcClient jdbc;

    private OrchestrationFixture fx;
    private UserSummary admin;
    private UserSummary tester;
    private TestHttp t;
    private UUID project;
    private String base;

    private void image(String name, String ref, String purpose) {
        if (images.list().stream().noneMatch(i -> i.name().equals(name))) {
            images.register(admin.id(), name, ref, purpose, name);
        }
    }

    @BeforeEach
    void setUp() {
        admin = newUser(accounts, Role.ADMIN, false, false);
        image("shell", "aisep/base:noble", "TEST");
        image("python", "aisep/python:1", "RUNTIME");
        image("node", "aisep/node:1", "RUNTIME");
        image("playwright", "aisep/playwright:1", "TOOL");
        image("k6", "aisep/k6:1", "TOOL");
        fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        fx.assignModel(admin.id(), MODEL);
        tester = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), tester.id(), Capability.TESTER, null);
        capabilities.grant(admin.id(), tester.id(), Capability.DEVELOPER, null);
        t = fx.login(tester);
        String runTests = """
                #!/bin/bash
                mkdir -p target/surefire-reports
                cat > target/surefire-reports/TEST-shop.xml <<'XML'
                <testsuite name="shop"><testcase classname="shop.Cart" name="adds AISEP-TC-0001" time="0.1"/>
                <testcase classname="shop.Cart" name="totals AISEP-TC-0002"><failure message="expected 10 but was 9"/></testcase>
                </testsuite>
                XML
                exit 1
                """;
        byte[] zip = new ZipFixtures().file("README.md", "# Shop\n").file("run-tests.sh", runTests)
                .file("site/index.html", "<!doctype html><title>Coffee shop</title><h1 id=\"welcome\">Welcome</h1>")
                .file("app.py", "import http.server, socketserver\nsocketserver.TCPServer.allow_reuse_address = True\n"
                        + "http.server.ThreadingHTTPServer(('0.0.0.0', 8000), http.server.SimpleHTTPRequestHandler).serve_forever()\n")
                .bytes();
        project = fx.readyProject(admin.id(), tester, t, "AUTONOMOUS", List.of("DEVELOPMENT", "TESTING"), 3, zip, TestingIT.REQUIREMENTS,
                List.of("bash run-tests.sh"));
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "test");
        base = "/api/v1/projects/" + project;
    }

    private static Map<String, Object> automated(String title, String category, List<String> tags, String... reqs) {
        Map<String, Object> m = new HashMap<>();
        m.put("title", title);
        m.put("requirementKeys", reqs.length == 0 ? List.of("FR-001") : List.of(reqs));
        m.put("category", category);
        m.put("objective", title);
        m.put("steps", List.of("Run the automated test"));
        m.put("expected", "The test passes");
        m.put("executionMode", "AUTOMATED");
        m.put("tags", tags);
        return m;
    }

    private void createCase(Map<String, Object> c) {
        TestHttp.Response r = t.post(base + "/test-cases", c);
        assertThat(r.status()).as(r.body()).isEqualTo(201);
    }

    private void asset(String path, String content) {
        assertThat(t.send("PUT", base + "/test-assets/content?path=" + path, Map.of("content", content, "expectedVersion", 0))
                .status()).isEqualTo(200);
    }

    private JsonNode runAndWait(String suiteKey) {
        TestHttp.Response started = t.send("POST", base + "/test-suites/" + suiteKey + "/runs", Map.of(), "Idempotency-Key",
                UUID.randomUUID().toString());
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        String runId = started.json().get("testRunId").asString();
        await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofSeconds(1)).until(() ->
                "INGESTED".equals(t.get(base + "/test-suite-runs/" + runId).json().get("run").get("status").asString()));
        JsonNode result = t.get(base + "/test-suite-runs/" + runId).json();
        String sandboxRun = result.get("run").get("sandboxRunId").asString();
        System.out.println("RUN " + runId + " summary: " + result.get("run").get("summary") + " detail: "
                + t.get("/api/v1/runs/" + sandboxRun).json().get("detail"));
        System.out.println("RUN " + runId + " log:\n" + t.get("/api/v1/runs/" + sandboxRun + "/log").body());
        return result;
    }

    private static Map<String, String> statusByCase(JsonNode run, Map<String, String> idToKey) {
        Map<String, String> out = new HashMap<>();
        for (JsonNode e : run.get("executions")) {
            String key = idToKey.get(e.get("caseVersionId").asString());
            out.put(key + (e.get("environment").asString().isBlank() ? "" : "@" + e.get("environment").asString()),
                    e.get("status").asString());
        }
        return out;
    }

    private Map<String, String> versionKeys() {
        Map<String, String> m = new HashMap<>();
        jdbc.sql("SELECT v.id, c.case_key FROM test_case_versions v JOIN test_cases c ON c.id = v.case_id WHERE c.project_id = :p")
                .param("p", project).query((rs, n) -> m.put(rs.getString(1), rs.getString(2))).list();
        return m;
    }

    @Test
    @Tag("FR-TST-004") @Tag("FR-TST-005") @Tag("FR-TST-006") @Tag("FR-TST-011") @Tag("BR-30")
    void pytestAndTheProjectsOwnTestCommandsReportThroughJunitXml() {
        createCase(automated("Cart adds items", "POSITIVE", List.of("unit")));            // TC-0001
        createCase(automated("Cart totals", "BOUNDARY", List.of("unit")));                // TC-0002
        createCase(automated("Cart without a test", "NEGATIVE", List.of("unit")));        // TC-0003
        asset("tests/test_cart.py", """
                import pytest

                @pytest.mark.parametrize("case", ["AISEP-TC-0001"])
                def test_adds(case):
                    assert 1 + 1 == 2

                @pytest.mark.parametrize("case", ["AISEP-TC-0002"])
                def test_totals(case):
                    assert 9 == 10, "expected 10 but was 9"
                """);
        t.post(base + "/test-suites", Map.of("name", "Unit (pytest)", "tags", List.of("unit"), "runner", "PYTEST"));
        JsonNode run = runAndWait("TS-01");
        Map<String, String> keys = versionKeys();
        assertThat(statusByCase(run, keys)).containsEntry("TC-0001", "PASS").containsEntry("TC-0002", "FAIL")
                .containsEntry("TC-0003", "NOT_RUN");
        JsonNode summary = run.get("run").get("summary");
        assertThat(summary.get("PASS").asInt()).isEqualTo(1);
        assertThat(summary.get("commit").asString()).hasSize(40);
        JsonNode fail = null;
        for (JsonNode e : run.get("executions")) {
            assertThat(e.get("label").asString()).isEqualTo("AUTOMATED");
            assertThat(e.get("executorType").asString()).isEqualTo("AGENT_JOB");
            assertThat(e.get("commitSha").asString()).isEqualTo(summary.get("commit").asString());
            if ("FAIL".equals(e.get("status").asString())) {
                fail = e;
            }
        }
        assertThat(fail.get("actual").asString()).contains("expected 10 but was 9");
        assertThat(fail.get("evidence").toString()).contains("reports/junit/pytest.xml").contains("sha256");

        // The project's own test commands: reports collected from target/surefire-reports even when the command fails.
        t.post(base + "/test-suites", Map.of("name", "Project tests", "tags", List.of("unit"), "runner", "PROJECT_COMMANDS"));
        JsonNode own = runAndWait("TS-02");
        assertThat(statusByCase(own, keys)).containsEntry("TC-0001", "PASS").containsEntry("TC-0002", "FAIL")
                .containsEntry("TC-0003", "NOT_RUN");
        assertThat(own.get("run").get("summary").get("runOutcome").asString()).isEqualTo("EXITED");

        // Coverage now shows the latest automated results.
        JsonNode fr1 = t.get(base + "/coverage").json().get("rows").get(0);
        assertThat(fr1.get("status").asString()).isEqualTo("FAIL");
    }

    @Test
    @Tag("FR-TST-008") @Tag("FR-EXE-012") @Tag("FR-TST-006")
    void playwrightRunsAgainstAnIsolatedStaticWebEnvironment() {
        createCase(automated("Home page shows the welcome", "COMPATIBILITY", List.of("e2e")));   // TC-0001
        createCase(automated("Home page has a cart link", "E2E", List.of("e2e")));               // TC-0002
        asset("env/web.yaml", """
                baseUrl: http://web:8080
                services:
                  - name: web
                    profile: static-web
                    root: site
                    port: 8080
                """);
        asset("e2e/home.spec.js", """
                const { test, expect } = require('@playwright/test');
                test('welcome AISEP-TC-0001', async ({ page }) => {
                  await page.goto('/');
                  await expect(page.locator('#welcome')).toHaveText('Welcome');
                });
                test('cart link AISEP-TC-0002', async ({ page }) => {
                  await page.goto('/');
                  await expect(page.locator('a#cart')).toBeVisible({ timeout: 2000 });
                });
                """);
        t.post(base + "/test-suites", Map.of("name", "E2E", "tags", List.of("e2e"), "runner", "PLAYWRIGHT", "environmentAsset",
                "env/web.yaml"));
        JsonNode run = runAndWait("TS-01");
        Map<String, String> s = statusByCase(run, versionKeys());
        assertThat(s).as(run.toString()).containsEntry("TC-0001@chromium", "PASS").containsEntry("TC-0002@chromium", "FAIL");
        // Firefox and WebKit cannot be installed in this build environment: the platform says so instead of passing.
        assertThat(s).containsEntry("TC-0001@firefox", "BLOCKED").containsEntry("TC-0001@webkit", "BLOCKED");
        assertThat(run.get("run").get("environment").get("services").get(0).get("name").asString()).isEqualTo("web");
    }

    @Test
    @Tag("FR-TST-007") @Tag("FR-TST-006") @Tag("FR-EXE-012")
    void k6ThresholdsComeFromTheNonFunctionalRequirement() {
        Map<String, Object> withTarget = automated("Search p95 under load", "PERFORMANCE", List.of("perf"), "FR-001");
        withTarget.put("automationRef", "k6/search.js");
        withTarget.put("nfrTarget", Map.of("requirementKey", "NFR-001", "metric", "response_time_p95_ms", "operator", "<",
                "value", 500));
        createCase(withTarget);                                                                    // TC-0001
        Map<String, Object> noTarget = automated("Search throughput", "LOAD", List.of("perf"));
        noTarget.put("automationRef", "k6/search.js");
        createCase(noTarget);                                                                      // TC-0002
        asset("env/api.yaml", """
                baseUrl: http://api:8000
                services:
                  - name: api
                    profile: python-app
                    port: 8000
                    start: "python3 app.py"
                """);
        asset("k6/search.js", """
                import http from 'k6/http';
                export const options = { vus: 2, iterations: 20, thresholds: { http_req_duration: ['p(95)<1'] } };
                export default function () { http.get(__ENV.AISEP_BASE_URL + '/README.md'); }
                """);
        t.post(base + "/test-suites", Map.of("name", "Performance", "tags", List.of("perf"), "runner", "K6", "environmentAsset",
                "env/api.yaml"));
        JsonNode run = runAndWait("TS-01");
        Map<String, String> s = statusByCase(run, versionKeys());
        // The script's own impossible threshold (p95 < 1 ms) is replaced by the NFR target (p95 < 500 ms).
        assertThat(s).as(run.toString()).containsEntry("TC-0001@k6", "PASS").containsEntry("TC-0002@k6", "NOT_RUN");
        List<String> nfr = new ArrayList<>();
        run.get("executions").forEach(e -> nfr.add(e.get("nfrResult").asString()));
        assertThat(nfr).containsExactlyInAnyOrder("TARGET_MET", "MEASURED_NO_TARGET");
        JsonNode measured = run.get("executions").get(0).get("measurements");
        assertThat(measured.get("http_reqs.count").asInt()).isEqualTo(20);
        JsonNode report = t.get(base + "/test-report").json();
        assertThat(report.get("performance")).hasSize(2);
    }

    @Test
    @Tag("FR-EXE-012") @Tag("BR-30")
    void anEnvironmentThatNeverBecomesReadyBlocksTheTests() {
        createCase(automated("Anything", "POSITIVE", List.of("smoke")));
        asset("env/broken.yaml", """
                services:
                  - name: api
                    profile: python-app
                    port: 8000
                    start: "python3 -c 'import sys; print(\\"cannot start\\"); sys.exit(3)'"
                    startupTimeoutSeconds: 10
                """);
        asset("tests/test_x.py", "def test_x():\n    assert True\n");
        t.post(base + "/test-suites", Map.of("name", "Smoke", "tags", List.of("smoke"), "runner", "PYTEST", "environmentAsset",
                "env/broken.yaml"));
        JsonNode run = runAndWait("TS-01");
        assertThat(run.get("executions").get(0).get("status").asString()).isEqualTo("BLOCKED");
        assertThat(run.get("executions").get(0).get("actual").asString()).contains("ENVIRONMENT_FAILED")
                .contains("stopped before it was ready");
        UUID sandboxRun = UUID.fromString(run.get("run").get("sandboxRunId").asString());
        assertThat(jdbc.sql("SELECT outcome FROM sandbox_runs WHERE id = :id").param("id", sandboxRun).query(String.class).single())
                .isEqualTo("ENVIRONMENT_FAILED");
    }

    @Test
    @Tag("FR-AGT-008") @Tag("BR-30") @Tag("FR-TST-005")
    void theTesterAgentDesignsWritesAndRunsTestsButNeverSetsAStatus() {
        SIM.script(
                SIM.toolTurn("t1", "submit_test_cases", Map.of("cases", List.of(automated("Search finds coffee", "POSITIVE",
                        List.of("agent"))))),
                SIM.toolTurn("t2", "write_test_asset", Map.of("path", "tests/test_search.py", "content",
                        "import pytest\n@pytest.mark.parametrize('c', ['AISEP-TC-0001'])\ndef test_search(c):\n    assert 'coffee' in 'coffee shop'\n")),
                SIM.toolTurn("t3", "run_test_suite", Map.of("tags", List.of("agent"), "runner", "PYTEST")),
                SIM.finalTurn("All tests pass, I certify it."));
        TestHttp.Response started = t.send("POST", base + "/agents/TESTER/sessions", Map.of("goal", "Test the search"),
                "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        String sessionId = started.json().get("sessionId").asString();
        await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofSeconds(1)).until(() -> List.of("COMPLETED", "FAILED")
                .contains(t.get("/api/v1/agent-sessions/" + sessionId).json().get("status").asString()));
        JsonNode calls = t.get("/api/v1/agent-sessions/" + sessionId + "/tool-calls").json();
        assertThat(calls.get(2).get("error").asBoolean()).as(calls.toString()).isFalse();
        assertThat(calls.get(2).get("result").asString()).contains("Results recorded by the platform").contains("TC-0001: PASS");
        JsonNode exec = jdbc.sql("SELECT row_to_json(e)::text FROM test_executions e WHERE project_id = :p").param("p", project)
                .query(String.class).list().stream().map(x -> new tools.jackson.databind.json.JsonMapper().readTree(x)).findFirst()
                .orElseThrow();
        assertThat(exec.get("purpose").asString()).isEqualTo("TEST_STAGE");
        assertThat(exec.get("agent_session_id").asString()).isEqualTo(sessionId);
        assertThat(exec.get("label").asString()).isEqualTo("AUTOMATED");
        // The final "I certify it" is commentary: the only result is the one read from the report.
        assertThat(jdbc.sql("SELECT count(*) FROM test_executions WHERE project_id = :p").param("p", project).query(Long.class)
                .single()).isEqualTo(1L);
    }

    @Test
    @Tag("FR-EXE-012") @Tag("FR-TST-006")
    void theTesterCanCheckATestEnvironmentBeforeRunningSuites() {
        asset("env/web.yaml", """
                baseUrl: http://web:8080
                services:
                  - name: web
                    profile: static-web
                    root: site
                    port: 8080
                """);
        SIM.script(SIM.toolTurn("e1", "deploy_test_environment", Map.of("environment", "env/web.yaml")),
                SIM.toolTurn("e2", "deploy_test_environment", Map.of("environment", "env/missing.yaml")),
                SIM.finalTurn("The environment works."));
        TestHttp.Response started = t.send("POST", base + "/agents/TESTER/sessions", Map.of("goal", "Check the environment"),
                "Idempotency-Key", UUID.randomUUID().toString());
        String sessionId = started.json().get("sessionId").asString();
        await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofSeconds(1)).until(() -> List.of("COMPLETED", "FAILED")
                .contains(t.get("/api/v1/agent-sessions/" + sessionId).json().get("status").asString()));
        JsonNode calls = t.get("/api/v1/agent-sessions/" + sessionId + "/tool-calls").json();
        assertThat(calls.get(0).get("error").asBoolean()).as(calls.toString()).isFalse();
        assertThat(calls.get(0).get("result").asString()).contains("\"ready\": true").contains("Test environment ready: web")
                .contains("-> HTTP 200");
        assertThat(calls.get(1).get("error").asBoolean()).isTrue();
        assertThat(calls.get(1).get("result").asString()).contains("is not in the test assets");
        assertThat(jdbc.sql("SELECT count(*) FROM test_executions WHERE project_id = :p").param("p", project).query(Long.class)
                .single()).as("an environment check records no results").isZero();
    }
}
