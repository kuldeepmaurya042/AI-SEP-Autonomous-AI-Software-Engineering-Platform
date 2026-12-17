package com.aisep.testing;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.orchestration.OrchestrationFixture;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.scm.ZipFixtures;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Test management without the sandbox (FR-TST-001..003, -005, -010, -012..015, FR-SCM-020, BR-31):
 * plans linked to the baseline, versioned cases validated as a batch, targets taken only from
 * non-functional requirements, the versioned test-assets area, results recorded only by people
 * holding TESTER, AI heuristic reviews kept apart, coverage and the report from stored executions.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class TestingIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("testing");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, TestProperties.forDatabase(DATABASE));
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
    @Autowired List<ToolProvider> providers;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    static final List<String[]> REQUIREMENTS = List.of(
            new String[] {"FUNCTIONAL", "Customers can search the catalogue by name."},
            new String[] {"FUNCTIONAL", "Customers can sign in."},
            new String[] {"NON_FUNCTIONAL", "95% of catalogue searches answer within 500 ms."});

    private static Map<String, Object> testCase(String title, List<String> reqs, String category, String mode, List<String> tags) {
        Map<String, Object> m = new HashMap<>();
        m.put("title", title);
        m.put("requirementKeys", reqs);
        m.put("category", category);
        m.put("objective", "Check " + title.toLowerCase());
        m.put("steps", List.of("Open the shop", "Do it"));
        m.put("expected", "It works");
        m.put("executionMode", mode);
        m.put("tags", tags);
        return m;
    }

    @Test
    @Tag("FR-TST-001") @Tag("FR-TST-002") @Tag("FR-TST-003") @Tag("FR-TST-005") @Tag("FR-TST-007") @Tag("FR-TST-010")
    @Tag("FR-TST-012") @Tag("FR-TST-013") @Tag("FR-TST-014") @Tag("FR-TST-015") @Tag("FR-SCM-020") @Tag("BR-31")
    @Tag("FR-AGT-007") @Tag("FR-AGT-008")
    void testDesignResultsCoverageAndTheReportFollowTheRules() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary tester = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), tester.id(), Capability.TESTER, null);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        OrchestrationFixture fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("DEVELOPMENT", "TESTING"), 3,
                new ZipFixtures().file("README.md", "# Shop\n").bytes(), REQUIREMENTS, List.of("bash test.sh"));
        for (UserSummary u : List.of(tester, dev)) {
            assertThat(o.post("/api/v1/projects/" + project + "/members", Map.of("userId", u.id().toString(), "role",
                    "CONTRIBUTOR")).status()).isIn(200, 201);
        }
        TestHttp t = fx.login(tester);
        TestHttp d = fx.login(dev);
        String base = "/api/v1/projects/" + project;

        // Plans are linked to the approved baseline (FR-TST-001); only TESTER designs tests.
        JsonNode plan = t.post(base + "/test-plans", Map.of("title", "Release 1", "objective", "Cover the baseline")).json();
        assertThat(plan.get("planKey").asString()).isEqualTo("TP-001");
        assertThat(plan.get("baselineNo").asInt()).isEqualTo(1);
        assertThat(d.post(base + "/test-plans", Map.of("title", "x")).status()).isEqualTo(403);

        // A batch with problems saves nothing and lists every reason.
        Map<String, Object> unknownReq = testCase("Search", List.of("FR-099"), "POSITIVE", "AUTOMATED", List.of("smoke"));
        Map<String, Object> badCategory = testCase("Search", List.of("FR-001"), "HAPPY_PATH", "AUTOMATED", List.of());
        Map<String, Object> heuristicFunctional = testCase("Look", List.of("FR-001"), "POSITIVE", "AI_HEURISTIC", List.of());
        Map<String, Object> wrongTarget = testCase("Fast search", List.of("NFR-001"), "PERFORMANCE", "AUTOMATED", List.of());
        wrongTarget.put("nfrTarget", Map.of("requirementKey", "NFR-001", "metric", "response_time_p95_ms", "operator", "<",
                "value", 200));
        Map<String, Object> functionalTarget = testCase("Fast", List.of("FR-001"), "PERFORMANCE", "AUTOMATED", List.of());
        functionalTarget.put("nfrTarget", Map.of("requirementKey", "FR-001", "metric", "response_time_p95_ms", "operator", "<",
                "value", 500));
        TestHttp.Response rejected = t.post(base + "/test-cases", Map.of("title", "x"));
        assertThat(rejected.status()).isIn(400, 422);
        ToolProvider tools = providers.stream().filter(p -> p.tools().stream().anyMatch(x -> x.key().equals("submit_test_cases")))
                .findFirst().orElseThrow();
        UUID session = UUID.randomUUID();
        ToolProvider.Result r = tools.execute(new ToolProvider.Invocation(session, UUID.randomUUID(), project, tester.id(), "TESTER",
                "submit_test_cases", json.writeValueAsString(Map.of("cases", List.of(unknownReq, badCategory, heuristicFunctional,
                        wrongTarget, functionalTarget)))));
        assertThat(r.error()).isTrue();
        assertThat(r.content()).contains("FR-099 is not a requirement of the approved baseline")
                .contains("the category must be one of").contains("USABILITY cases only")
                .contains("the target value 200 does not appear in NFR-001").contains("FR-001 is not one");
        assertThat(jdbc.sql("SELECT count(*) FROM test_cases WHERE project_id = :p").param("p", project).query(Long.class).single())
                .isZero();

        // A valid batch: functional, a performance case whose target comes from NFR-001, a manual and a heuristic case.
        Map<String, Object> perf = testCase("Search under load", List.of("FR-001"), "PERFORMANCE", "AUTOMATED", List.of("perf"));
        perf.put("nfrTarget", Map.of("requirementKey", "NFR-001", "metric", "response_time_p95_ms", "operator", "<", "value", 500));
        perf.put("automationRef", "k6/search.js");
        Map<String, Object> usability = testCase("Search is easy to find", List.of("FR-001"), "USABILITY", "AI_HEURISTIC", List.of());
        r = tools.execute(new ToolProvider.Invocation(session, UUID.randomUUID(), project, tester.id(), "TESTER", "submit_test_cases",
                json.writeValueAsString(Map.of("cases", List.of(
                        testCase("Search by name", List.of("FR-001"), "POSITIVE", "AUTOMATED", List.of("smoke", "regression")),
                        perf, usability)))));
        assertThat(r.error()).as(r.content()).isFalse();
        assertThat(r.content()).contains("TC-0001 v1", "TC-0002 v1", "TC-0003 v1");
        r = tools.execute(new ToolProvider.Invocation(session, UUID.randomUUID(), project, tester.id(), "TESTER",
                "record_manual_procedure", json.writeValueAsString(testCase("Sign in with a wrong password", List.of("FR-002"),
                        "NEGATIVE", "AUTOMATED", List.of()))));
        assertThat(r.content()).contains("TC-0004 v1").contains("a person with Tester capability");
        JsonNode cases = t.get(base + "/test-cases").json();
        assertThat(cases).hasSize(4);
        JsonNode perfCase = cases.get(1);
        assertThat(perfCase.get("requirementKeys").toString()).contains("NFR-001");
        assertThat(perfCase.get("nfrTarget").get("metric").asString()).isEqualTo("response_time_p95_ms");
        assertThat(cases.get(3).get("executionMode").asString()).isEqualTo("MANUAL");
        assertThat(cases.get(0).get("steps")).hasSize(2);

        // A new version of an existing case (FR-TST-002); versions are kept.
        String tc1 = cases.get(0).get("id").asString();
        Map<String, Object> v2 = testCase("Search by partial name", List.of("FR-001"), "BOUNDARY", "AUTOMATED", List.of("regression"));
        v2.put("changeNote", "Cover partial names");
        assertThat(t.send("PUT", "/api/v1/test-cases/" + tc1, v2).status()).as("names the version it edits").isEqualTo(400);
        v2.put("expectedVersion", 1);
        assertThat(t.send("PUT", "/api/v1/test-cases/" + tc1, v2).status()).isEqualTo(200);
        // NFR-REL-04: a second editor who also opened version 1 is refused instead of overwriting version 2.
        Map<String, Object> rival = testCase("Search by exact name", List.of("FR-001"), "BOUNDARY", "AUTOMATED", List.of("regression"));
        rival.put("expectedVersion", 1);
        TestHttp.Response refused = t.send("PUT", "/api/v1/test-cases/" + tc1, rival);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo("STALE_VERSION");
        JsonNode detail = t.get("/api/v1/test-cases/" + tc1).json();
        assertThat(detail.get("case").get("version").asInt()).isEqualTo(2);
        assertThat(detail.get("versions")).hasSize(2);
        assertThat(detail.get("versions").get(1).get("title").asString()).isEqualTo("Search by name");

        // Only a person holding TESTER records results (FR-TST-005, BR-31); the Developer cannot.
        String tc4 = cases.get(3).get("id").asString();
        assertThat(d.post("/api/v1/test-cases/" + tc4 + "/executions", Map.of("status", "PASS")).status()).isEqualTo(403);
        assertThat(t.post("/api/v1/test-cases/" + tc4 + "/executions", Map.of("status", "FAIL")).status())
                .as("a failure needs the actual result").isEqualTo(400);
        JsonNode manual = t.post("/api/v1/test-cases/" + tc4 + "/executions", Map.of("status", "FAIL", "actual",
                "Signed in anyway", "environment", "Firefox 140", "commitSha", "abc1234")).json();
        assertThat(manual.get("label").asString()).isEqualTo("HUMAN-EXECUTED");
        assertThat(manual.get("executorType").asString()).isEqualTo("HUMAN");
        assertThat(manual.get("executedBy").asString()).isEqualTo(tester.id().toString());
        // DATA-10: a wrong entry is corrected by a new result naming it; the first record is not changed.
        String wrong = manual.get("id").asString();
        JsonNode corrected = t.post("/api/v1/test-cases/" + tc4 + "/executions", Map.of("status", "FAIL", "actual",
                "Signed in anyway", "environment", "Firefox 141", "commitSha", "abc1234", "corrects", wrong)).json();
        assertThat(corrected.get("corrects").asString()).isEqualTo(wrong);
        assertThat(t.post("/api/v1/test-cases/" + tc4 + "/executions", Map.of("status", "FAIL", "actual", "x", "corrects", wrong))
                .status()).as("corrected once; correct the correction").isEqualTo(409);
        assertThat(t.post("/api/v1/test-cases/" + tc1 + "/executions", Map.of("status", "PASS", "actual", "x", "corrects", wrong))
                .status()).as("same case only").isEqualTo(400);
        assertThat(jdbc.sql("SELECT environment FROM test_executions WHERE id = :id").param("id", UUID.fromString(wrong))
                .query(String.class).single()).isEqualTo("Firefox 140");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'TEST_RESULT_CORRECTED'").query(Long.class).single())
                .isEqualTo(1);
        assertThat(t.post("/api/v1/test-cases/" + tc1 + "/executions", Map.of("status", "PASS", "actual", "ok")).status())
                .isEqualTo(201);
        // The table itself refuses mixed labels (ISS-11).
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO test_executions (id, project_id, case_id, case_version_id, executor_type, status, label,
                            purpose, executed_at)
                        SELECT gen_random_uuid(), project_id, case_id, case_version_id, 'AGENT_JOB', 'PASS', 'HUMAN-EXECUTED',
                            'MANUAL', now() FROM test_executions LIMIT 1
                        """).update()).hasMessageContaining("ck_test_executions_label");
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO test_executions (id, project_id, case_id, case_version_id, executor_type, status, label,
                            purpose, executed_at)
                        SELECT gen_random_uuid(), project_id, case_id, case_version_id, 'AGENT_JOB', 'PASS', 'AI-HEURISTIC',
                            'TEST_STAGE', now() FROM test_executions LIMIT 1
                        """).update()).hasMessageContaining("ck_test_executions_label");

        // The AI heuristic review is labelled AI-HEURISTIC and never passes or fails (FR-TST-014).
        ToolProvider.Result h = tools.execute(new ToolProvider.Invocation(session, UUID.randomUUID(), project, tester.id(), "TESTER",
                "submit_heuristic_review", json.writeValueAsString(Map.of("caseKey", "TC-0003", "observations",
                        "The search field has no visible label.", "verdict", "CONCERNS"))));
        assertThat(h.error()).as(h.content()).isFalse();
        ToolProvider.Result notHeuristic = tools.execute(new ToolProvider.Invocation(session, UUID.randomUUID(), project, tester.id(),
                "TESTER", "submit_heuristic_review", json.writeValueAsString(Map.of("caseKey", "TC-0001", "observations", "x",
                        "verdict", "NO_CONCERNS"))));
        assertThat(notHeuristic.error()).isTrue();
        JsonNode usabilityDetail = t.get("/api/v1/test-cases/" + cases.get(2).get("id").asString()).json();
        assertThat(usabilityDetail.get("executions").get(0).get("label").asString()).isEqualTo("AI-HEURISTIC");
        assertThat(usabilityDetail.get("executions").get(0).get("status").asString()).isEqualTo("NOT_RUN");
        assertThat(usabilityDetail.get("case").get("latest").isNull()).as("a heuristic review is not a result").isTrue();

        // Test assets: versioned in AI-SEP (FR-SCM-020, FR-TST-010).
        assertThat(t.send("PUT", base + "/test-assets/content?path=k6/search.js", Map.of("content", "export default 1;"))
                .status()).as("expectedVersion required").isEqualTo(400);
        assertThat(t.send("PUT", base + "/test-assets/content?path=k6/search.js", Map.of("content", "export default 1;",
                "expectedVersion", 0)).json().get("version").asInt()).isEqualTo(1);
        assertThat(t.send("PUT", base + "/test-assets/content?path=k6/search.js", Map.of("content", "export default 1;",
                "expectedVersion", 1)).json().get("version").asInt()).as("same content, same version").isEqualTo(1);
        JsonNode opened = t.get(base + "/test-assets/content?path=k6/search.js").json();
        assertThat(opened.get("version").asInt()).isEqualTo(1);
        assertThat(t.send("PUT", base + "/test-assets/content?path=k6/search.js", Map.of("content", "export default 2;",
                "changeNote", "v2", "expectedVersion", opened.get("version").asInt())).json().get("version").asInt()).isEqualTo(2);
        // NFR-REL-04: an edit of version 1 after version 2 was saved is refused, not silently lost.
        TestHttp.Response staleAsset = t.send("PUT", base + "/test-assets/content?path=k6/search.js", Map.of("content",
                "export default 3;", "expectedVersion", 1));
        assertThat(staleAsset.status()).isEqualTo(409);
        assertThat(staleAsset.json().get("code").asString()).isEqualTo("STALE_VERSION");
        assertThat(t.send("PUT", base + "/test-assets/content?path=../escape.js", Map.of("content", "x", "expectedVersion", 0))
                .status()).isEqualTo(400);
        assertThat(d.send("PUT", base + "/test-assets/content?path=x.js", Map.of("content", "x", "expectedVersion", 0)).status())
                .isEqualTo(403);
        assertThat(t.get(base + "/test-assets/content?path=k6/search.js&version=1").json().get("content").asString())
                .isEqualTo("export default 1;");
        assertThat(t.send("DELETE", base + "/test-assets/content?path=k6/search.js", null).status()).isEqualTo(200);
        assertThat(t.get(base + "/test-assets").json()).isEmpty();
        assertThat(t.get(base + "/test-assets/history?path=k6/search.js").json()).hasSize(3);

        // Suites are tagged sets (FR-TST-011).
        JsonNode suite = t.post(base + "/test-suites", Map.of("name", "Regression", "tags", List.of("regression"), "runner",
                "PYTEST")).json();
        assertThat(suite.get("key").asString()).isEqualTo("TS-01");
        assertThat(suite.get("version").asInt()).isEqualTo(1);
        Map<String, Object> rename = new java.util.HashMap<>(Map.of("name", "Regression (all)", "tags", List.of("regression"),
                "runner", "PYTEST"));
        assertThat(t.send("PUT", base + "/test-suites/TS-01", rename).status()).as("expectedVersion required").isEqualTo(400);
        rename.put("expectedVersion", 1);
        TestHttp.Response renamed = t.send("PUT", base + "/test-suites/TS-01", rename);
        assertThat(renamed.status()).as(renamed.body()).isEqualTo(200);
        assertThat(renamed.json().get("version").asInt()).isEqualTo(2);
        assertThat(t.send("PUT", base + "/test-suites/TS-01", rename).status()).as("NFR-REL-04: stale edit").isEqualTo(409);
        assertThat(t.post(base + "/test-suites", Map.of("name", "Bad", "tags", List.of("Bad Tag"), "runner", "PYTEST")).status())
                .isEqualTo(400);
        assertThat(t.post(base + "/test-suites/TS-01/runs", Map.of()).status()).as("no pytest assets yet").isEqualTo(422);

        // Coverage and the report come from stored executions (FR-TST-012, -013).
        JsonNode coverage = t.get(base + "/coverage").json();
        assertThat(coverage.get("requirements").asInt()).isEqualTo(3);
        JsonNode fr1 = coverage.get("rows").get(0);
        assertThat(fr1.get("key").asString()).isEqualTo("FR-001");
        assertThat(fr1.get("status").asString()).as("one case passed, others not run").isEqualTo("PARTIAL");
        JsonNode fr2 = coverage.get("rows").get(1);
        assertThat(fr2.get("status").asString()).isEqualTo("FAIL");
        assertThat(coverage.get("rows").get(2).get("status").asString()).isEqualTo("NOT_RUN");
        JsonNode report = t.get(base + "/test-report").json();
        assertThat(report.get("byLabel").get("HUMAN-EXECUTED").asInt()).isEqualTo(2);
        assertThat(report.get("byLabel").get("AI-HEURISTIC").asInt()).isEqualTo(1);
        assertThat(report.get("functional").get("FAIL").asInt()).isEqualTo(1);
        assertThat(report.get("aiHeuristic").get(0).get("verdict").asString()).isEqualTo("CONCERNS");
        assertThat(report.get("failingOrBlocked").get(0).get("case").asString()).isEqualTo("TC-0004");
        assertThat(report.get("basis").asString()).contains("stored execution");
        assertThat(d.get(base + "/coverage").status()).as("project members read").isEqualTo(200);

        // read_tests shows results as the platform recorded them.
        ToolProvider.Result read = tools.execute(new ToolProvider.Invocation(session, UUID.randomUUID(), project, tester.id(),
                "TESTER", "read_tests", "{\"part\":\"cases\"}"));
        assertThat(read.untrusted()).isTrue();
        assertThat(read.content()).contains("TC-0004 v1").contains("latest: FAIL (HUMAN-EXECUTED)");

        // Retiring keeps history; a retired case takes no results.
        assertThat(t.post("/api/v1/test-cases/" + tc4 + "/retire", Map.of()).status()).isEqualTo(200);
        assertThat(t.post("/api/v1/test-cases/" + tc4 + "/executions", Map.of("status", "PASS")).status()).isEqualTo(422);
    }
}
