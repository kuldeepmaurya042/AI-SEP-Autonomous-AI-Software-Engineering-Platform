package com.aisep.release;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.aisep.orchestration.OrchestrationFixture.stage;
import static com.aisep.orchestration.OrchestrationFixture.status;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipInputStream;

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
import com.aisep.requirements.domain.ArchitectureArtifactType;
import com.aisep.scm.ZipFixtures;
import com.aisep.testsupport.AnthropicSimulator;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;

import tools.jackson.databind.JsonNode;

/**
 * Release management end to end (FR-RLS-001..005, REL-01..15, BR-40..42): a full-scope project run by
 * the orchestration engine with the simulated Anthropic API, then built, tested, scanned, documented
 * and deployment-verified in the real Docker sandbox. Every criterion is evaluated with evidence; the
 * candidate is prepared and packaged automatically; READY_FOR_RELEASE comes only from the evaluation;
 * the Owner's final approval records RELEASED, any other decision sends the project back to work; a
 * limited-scope project is never released.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class ReleaseIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("release");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
    private static final String MODEL = "release-model-1";
    private static final AnthropicSimulator SIM = new AnthropicSimulator(API, MODEL);
    static final List<String> ALL_STAGES = List.of("ARCHITECTURE", "DEVELOPMENT", "TESTING", "SECURITY_REVIEW", "DOCUMENTATION");

    static {
        API.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.ai.anthropic-api-key", "sk-ant-test-release-00000000000000");
        props.put("aisep.ai.base-url", "http://127.0.0.1:" + API.port());
        props.put("aisep.ai.max-retries", "0");
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("aisep.orchestration.sweep", "PT2S");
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

    private void image(String name, String ref, String purpose) {
        if (images.list().stream().noneMatch(i -> i.name().equals(name))) {
            images.register(admin.id(), name, ref, purpose, name);
        }
    }

    @BeforeEach
    void setUp() {
        admin = newUser(accounts, Role.ADMIN, false, false);
        image("shell", "aisep/base:noble", "BUILD");
        image("trivy", "aisep/trivy:1", "TOOL");
        image("render", "aisep/render:1", "TOOL");
        fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        fx.assignModel(admin.id(), MODEL);
    }

    private static Map<String, Object> task(String key, String stage, List<String> deps) {
        return Map.of("key", key, "title", "Work for " + stage, "description", "Do the " + stage.toLowerCase() + " work",
                "stage", stage, "dependsOn", deps, "requirementKeys", List.of("FR-001"));
    }

    private void plan(TestHttp o, UUID project, List<String> stages) {
        List<Map<String, Object>> tasks = new ArrayList<>();
        String previous = null;
        for (String s : stages) {
            String key = "K" + (tasks.size() + 1);
            tasks.add(task(key, s, previous == null ? List.of() : List.of(previous)));
            previous = key;
        }
        SIM.script(SIM.toolTurn("p1", "propose_plan", Map.of("goal", "Coffee shop", "tasks", tasks)), SIM.finalTurn("Plan proposed."));
        TestHttp.Response r = o.send("POST", "/api/v1/projects/" + project + "/plans", Map.of("goal", "Build the shop"),
                "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(r.status()).as(r.body()).isEqualTo(202);
        fx.awaitSessionDone(o, r.json().get("sessionId").asString());
    }

    /** The Architect's turns: every artifact type the design documents need, and one ADR. */
    private static List<String> architectTurns() {
        List<String> turns = new ArrayList<>();
        int i = 0;
        for (ArchitectureArtifactType t : ArchitectureArtifactType.values()) {
            turns.add(SIM.toolTurn("a" + i++, "submit_architecture", Map.of("artifactType", t.name(), "title", t.label(),
                    "content", "# " + t.label() + "\n\nThe coffee shop " + t.label().toLowerCase() + ": one Python service.",
                    "basis", List.of(Map.of("statement", "Customers order coffee", "classification", "CONFIRMED_REQUIREMENT",
                            "requirementKeys", List.of("FR-001"))))));
        }
        turns.add(SIM.toolTurn("adr", "submit_adr", Map.of("title", "Use one Python service", "status", "ACCEPTED",
                "context", "Small shop", "decision", "One deployable", "alternatives", "Microservices",
                "consequences", "Simple operations", "requirementKeys", List.of("FR-001", "FR-002"))));
        turns.add(SIM.finalTurn("Architecture delivered."));
        return turns;
    }

    private static final String RUN_TESTS = """
            #!/bin/bash
            mkdir -p target/surefire-reports
            cat > target/surefire-reports/TEST-shop.xml <<'XML'
            <testsuite name="shop"><testcase classname="shop.Menu" name="search AISEP-TC-0001" time="0.1"/></testsuite>
            XML
            echo "tests passed"
            """;

    private static byte[] source() {
        return new ZipFixtures().file("README.md", "# Coffee shop\n").file(".gitignore", "dist/\ntarget/\n").file("build.sh", "echo built\nmkdir -p dist && echo app > dist/app.txt\n")
                .file("run-tests.sh", RUN_TESTS).bytes();
    }

    private static Map<String, JsonNode> criteria(JsonNode readiness) {
        Map<String, JsonNode> m = new LinkedHashMap<>();
        readiness.get("criteria").forEach(c -> m.put(c.get("id").asString(), c));
        return m;
    }

    private static boolean met(JsonNode readiness, String id) {
        return criteria(readiness).get(id).get("met").asBoolean();
    }

    private JsonNode readiness(TestHttp h, String base) {
        TestHttp.Response r = h.get(base + "/release-readiness");
        assertThat(r.status()).as(r.body()).isEqualTo(200);
        return r.json();
    }

    private void awaitRun(TestHttp h, String runId) {
        await().atMost(Duration.ofMinutes(5)).pollInterval(Duration.ofSeconds(1)).until(() -> {
            JsonNode run = h.get("/api/v1/runs/" + runId).json();
            return run.hasNonNull("outcome") && !run.get("outcome").asString().isBlank();
        });
    }

    private JsonNode generatedDocuments(TestHttp h, String base) {
        return h.get(base + "/generated-documents").json();
    }

    private void awaitRendered(TestHttp h, String base) {
        await().atMost(Duration.ofMinutes(15)).pollInterval(Duration.ofSeconds(3)).until(() -> {
            for (JsonNode d : generatedDocuments(h, base)) {
                if ("RENDERING".equals(d.get("status").asString())) {
                    return false;
                }
            }
            return true;
        });
    }

    private void awaitState(TestHttp h, String base, UUID project, ProjectState state) {
        try {
            await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofSeconds(1)).until(() ->
                    projects.find(project).orElseThrow().state() == state);
        } catch (org.awaitility.core.ConditionTimeoutException e) {
            throw new AssertionError("Not " + state + "; readiness: " + h.get(base + "/release-readiness").body() + "; releases: "
                    + h.get(base + "/releases").body() + "; jobs: " + jdbc.sql("SELECT type || ':' || status || ':' || "
                    + "coalesce(error_message, '') FROM jobs WHERE project_id = :p AND type = 'release.prepare'").param("p", project)
                    .query(String.class).list(), e);
        }
    }

    private String pendingFinalRelease(TestHttp o, String base) {
        for (JsonNode h : o.get(base + "/approvals").json().get("history")) {
            if ("FINAL_RELEASE".equals(h.get("checkpoint").asString()) && "PENDING".equals(h.get("decision").asString())) {
                return h.get("id").asString();
            }
        }
        return null;
    }

    @Test
    @Tag("FR-RLS-001") @Tag("FR-RLS-002") @Tag("FR-RLS-003") @Tag("FR-RLS-004") @Tag("FR-RLS-005") @Tag("BR-40") @Tag("BR-41")
    @Tag("REL-01") @Tag("REL-02") @Tag("REL-03") @Tag("REL-04") @Tag("REL-05") @Tag("REL-06") @Tag("REL-07") @Tag("REL-08")
    @Tag("REL-09") @Tag("REL-10") @Tag("REL-11") @Tag("REL-12") @Tag("REL-13") @Tag("REL-14") @Tag("REL-15") @Tag("DATA-11")
    void aFullScopeProjectIsReleasedOnlyWithEveryCriterionMetAndTheOwnersFinalApproval() throws Exception {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary contributor = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        for (Capability c : List.of(Capability.ARCHITECT, Capability.DEVELOPER, Capability.TESTER, Capability.SECURITY_TESTER,
                Capability.DOCUMENTATION)) {
            capabilities.grant(admin.id(), owner.id(), c, null);
        }
        capabilities.grant(admin.id(), contributor.id(), Capability.DEVELOPER, null);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", ALL_STAGES, 3, source(),
                List.<String[]>of(new String[] {"FUNCTIONAL", "Customers can search the menu by name."},
                        new String[] {"FUNCTIONAL", "Customers can order a coffee."}), List.of("bash run-tests.sh"));
        String base = "/api/v1/projects/" + project;
        o.post(base + "/members", Map.of("userId", contributor.id().toString(), "role", "CONTRIBUTOR"));
        o.post(base + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));
        TestHttp c = fx.login(contributor);
        TestHttp v = fx.login(viewer);
        TestHttp adm = fx.login(admin);

        // --- The orchestrated run over all five stages (simulated agents; the Developer commits).
        plan(o, project, ALL_STAGES);
        List<String> turns = new ArrayList<>(architectTurns());
        turns.add(SIM.toolTurn("d1", "submit_implementation_plan", Map.of("summary", "One step", "items", List.of(
                Map.of("key", "I1", "title", "Menu search", "requirementKeys", List.of("FR-001"))))));
        turns.add(SIM.finalTurn("Planned."));
        turns.add(SIM.toolTurn("w1", "write_file", Map.of("path", "app.py", "content", "print('coffee')\n")));
        turns.add(SIM.toolTurn("w2", "commit_changes", Map.of("message", "Add the shop", "branch", "aisep/shop")));
        turns.add(SIM.finalTurn("Implemented."));
        turns.add(SIM.finalTurn("Testing designed."));
        turns.add(SIM.toolTurn("s1", "submit_threat_model", Map.of("components", List.of(Map.of("name", "Menu API",
                "threats", List.of(Map.of("category", "TAMPERING", "threat", "Orders altered in transit", "mitigation",
                        "TLS only", "status", "MITIGATED", "requirementKeys", List.of("FR-002"))))))));
        turns.add(SIM.finalTurn("Security reviewed."));
        turns.add(SIM.finalTurn("Documentation planned."));
        SIM.script(turns.toArray(String[]::new));
        TestHttp.Response confirmed = o.post(base + "/preflight/confirm", Map.of());
        assertThat(confirmed.status()).as(confirmed.body() + " " + o.get(base + "/preflight").body()).isEqualTo(200);
        JsonNode ex = fx.awaitExecution(o, project, "completed", e -> status(e, "COMPLETED"));
        for (String s : ALL_STAGES) {
            assertThat(stage(ex, s)).as(s).isEqualTo("COMPLETE");
        }
        assertThat(projects.find(project).orElseThrow().state()).as("a full scope stays in progress").isEqualTo(ProjectState.IN_PROGRESS);

        // --- Readiness before the evidence (FR-RLS-002): each criterion with its detail.
        JsonNode r0 = readiness(v, base);
        assertThat(r0.get("ready").asBoolean()).isFalse();
        assertThat(r0.get("criteria")).hasSize(15);
        assertThat(r0.get("commitSha").asString()).hasSize(40);
        String head = r0.get("commitSha").asString();
        for (String id : List.of("REL-01", "REL-02", "REL-03", "REL-09", "REL-10", "REL-15")) {
            assertThat(met(r0, id)).as(id + ": " + criteria(r0).get(id).get("detail")).isTrue();
        }
        for (String id : List.of("REL-04", "REL-05", "REL-08", "REL-11", "REL-12", "REL-13", "REL-14")) {
            assertThat(met(r0, id)).as(id).isFalse();
        }
        assertThat(r0.get("requiredDocuments")).hasSize(10);
        assertThat(criteria(r0).get("REL-01").get("evidence").get(0).get("type").asString()).isEqualTo("BASELINE");
        JsonNode stages = v.get(base + "/stage-status").json();
        assertThat(stages.get("stages")).hasSize(4);
        // No API sets READY_FOR_RELEASE (BR-40): preparing is refused while criteria are unmet.
        TestHttp.Response early = c.post(base + "/releases", Map.of());
        assertThat(early.status()).as(early.body()).isEqualTo(422);
        assertThat(early.json().get("code").asString()).isEqualTo("CRITERIA_NOT_MET");
        assertThat(early.json().get("detail").asString()).contains("REL-04").doesNotContain("REL-14");
        assertThat(o.send("PUT", base + "/state", Map.of("state", "READY_FOR_RELEASE")).status()).isIn(404, 405);
        assertThat(o.post(base + "/transitions", Map.of("to", "RELEASED")).status()).isIn(404, 405);
        assertThat(v.post(base + "/releases", Map.of()).status()).isEqualTo(403);
        assertThat(c.post(base + "/deployment-verifications", Map.of()).json().get("code").asString()).isEqualTo("NO_GUIDE");

        // --- Build at the head (REL-04).
        TestHttp.Response build = o.send("POST", base + "/builds", Map.of(), "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(build.status()).as(build.body()).isEqualTo(202);
        awaitRun(o, build.json().get("runId").asString());

        // --- An automated test case for FR-001 run through the project's test commands (REL-05, REL-06).
        TestHttp.Response tc = o.post(base + "/test-cases", Map.of("title", "Search the menu", "requirementKeys", List.of("FR-001"),
                "category", "POSITIVE", "objective", "Search", "steps", List.of("Run the automated test"), "expected", "Found",
                "executionMode", "AUTOMATED", "tags", List.of("unit")));
        assertThat(tc.status()).as(tc.body()).isEqualTo(201);
        assertThat(o.post(base + "/test-plans", Map.of("title", "Release 1", "objective", "Cover the baseline")).status()).isIn(200, 201);
        o.post(base + "/test-suites", Map.of("name", "Project tests", "tags", List.of("unit"), "runner", "PROJECT_COMMANDS"));
        TestHttp.Response testRun = o.send("POST", base + "/test-suites/TS-01/runs", Map.of(), "Idempotency-Key",
                UUID.randomUUID().toString());
        assertThat(testRun.status()).as(testRun.body()).isEqualTo(202);
        String testRunId = testRun.json().get("testRunId").asString();
        await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofSeconds(1)).until(() ->
                "INGESTED".equals(o.get(base + "/test-suite-runs/" + testRunId).json().get("run").get("status").asString()));

        JsonNode suiteRun = o.get(base + "/test-suite-runs/" + testRunId).json();
        assertThat(suiteRun.get("executions").toString()).as(suiteRun.toString()).contains("\"PASS\"");
        assertThat(suiteRun.get("run").get("summary").get("commit").asString()).isEqualTo(head);

        // --- A confirmed scope and an ingested Trivy secret scan of the source (REL-08), no findings (REL-09).
        Instant now = Instant.now();
        JsonNode scope = o.post(base + "/security/scopes", Map.of("targets", List.of(Map.of("type", "SOURCE", "ref", "")),
                "tools", List.of("TRIVY_SECRET"), "windowStart", now.minus(1, ChronoUnit.HOURS).toString(), "windowEnd",
                now.plus(1, ChronoUnit.DAYS).toString(), "authorizationStatement", "The Owner authorizes scanning the source.")).json();
        assertThat(o.post("/api/v1/security/scopes/" + scope.get("id").asString() + "/confirm", Map.of()).status()).isEqualTo(200);
        TestHttp.Response scan = o.send("POST", base + "/security/scans", Map.of("tool", "TRIVY_SECRET"), "Idempotency-Key",
                UUID.randomUUID().toString());
        assertThat(scan.status()).as(scan.body()).isEqualTo(202);
        await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofSeconds(1)).until(() -> {
            for (JsonNode s : o.get(base + "/security/scans").json()) {
                if ("INGESTED".equals(s.get("status").asString())) {
                    return true;
                }
            }
            return false;
        });

        JsonNode r1 = readiness(o, base);
        for (String id : List.of("REL-04", "REL-05", "REL-06", "REL-07", "REL-08", "REL-09")) {
            assertThat(met(r1, id)).as(id + ": " + criteria(r1).get(id).get("detail")).isTrue();
        }
        assertThat(criteria(r1).get("REL-04").get("evidence").get(0).get("type").asString()).isEqualTo("RUN");

        // --- Traceability (REL-12): FR-002 has no test; the Owner records a deviation, which can be withdrawn.
        assertThat(met(r1, "REL-12")).isFalse();
        assertThat(criteria(r1).get("REL-12").get("detail").asString()).contains("FR-002");
        Map<String, String> deviation = Map.of("requirementKey", "FR-002", "reason", "Ordering is verified by hand at the counter.");
        assertThat(c.post(base + "/release-deviations", deviation).status()).as("Owner only").isEqualTo(403);
        assertThat(o.post(base + "/release-deviations", Map.of("requirementKey", "FR-002", "reason", "short")).status()).isEqualTo(400);
        assertThat(o.post(base + "/release-deviations", Map.of("requirementKey", "FR-999", "reason", "Not in the baseline at all.")).status())
                .isIn(400, 422);
        TestHttp.Response dev = o.post(base + "/release-deviations", deviation);
        assertThat(dev.status()).as(dev.body()).isEqualTo(201);
        assertThat(o.post(base + "/release-deviations", deviation).status()).as("one active per requirement").isEqualTo(409);
        assertThat(met(readiness(o, base), "REL-12")).isTrue();
        assertThat(o.post("/api/v1/release-deviations/" + dev.json().get("id").asString() + "/withdraw", Map.of()).status()).isEqualTo(200);
        assertThat(met(readiness(o, base), "REL-12")).isFalse();
        assertThat(o.post(base + "/release-deviations", deviation).status()).isEqualTo(201);
        assertThat(v.get(base + "/release-deviations").json()).hasSize(2);

        // --- The required documents at the head (REL-11).
        JsonNode required = r1.get("requiredDocuments");
        for (JsonNode t : required) {
            TestHttp.Response g = o.post(base + "/generated-documents", Map.of("type", t.asString()));
            assertThat(g.status()).as(t + ": " + g.body()).isEqualTo(202);
        }
        awaitRendered(o, base);
        Map<String, String> docStatus = new LinkedHashMap<>();
        for (JsonNode d : generatedDocuments(o, base)) {
            String gaps = "";
            if (!"COMPLETE".equals(d.get("status").asString())) {
                gaps = " " + o.get("/api/v1/generated-documents/" + d.get("id").asString() + "/versions/"
                        + d.get("currentVersion").asInt()).json().get("gaps");
            }
            docStatus.put(d.get("type").asString(), d.get("status").asString() + gaps);
        }
        System.out.println("RELEASE DOCUMENTS " + docStatus);
        JsonNode r2 = readiness(o, base);
        assertThat(met(r2, "REL-11")).as(criteria(r2).get("REL-11").get("detail").asString()).isTrue();
        assertThat(criteria(r2).get("REL-11").get("evidence")).hasSize(10);

        // --- Deployment verification from the generated guide in the sandbox (REL-13).
        assertThat(v.post(base + "/deployment-verifications", Map.of()).status()).isEqualTo(403);
        TestHttp.Response verify = c.post(base + "/deployment-verifications", Map.of());
        assertThat(verify.status()).as(verify.body()).isEqualTo(202);
        assertThat(verify.json().get("commitSha").asString()).isEqualTo(head);
        assertThat(verify.json().get("commands").toString()).contains("bash build.sh").contains("bash run-tests.sh")
                .contains("cp -R /workspace/src /workspace/work/app");
        String deployRun = verify.json().get("runId").asString();
        awaitRun(o, deployRun);
        JsonNode run = o.get("/api/v1/runs/" + deployRun).json();
        assertThat(run.get("kind").asString()).isEqualTo("DEPLOY");
        assertThat(run.get("exitCode").asInt()).as(o.get("/api/v1/runs/" + deployRun + "/log").body()).isZero();
        assertThat(o.get("/api/v1/runs/" + deployRun + "/log").body()).contains("built").contains("tests passed");

        // --- Everything but REL-14 is met: the candidate is prepared and packaged automatically, then READY (FR-RLS-003/-005).
        readiness(o, base);
        awaitState(o, base, project, ProjectState.READY_FOR_RELEASE);
        JsonNode r3 = readiness(v, base);
        assertThat(r3.get("ready").asBoolean()).as(r3.toString()).isTrue();
        for (JsonNode crit : r3.get("criteria")) {
            assertThat(crit.get("met").asBoolean()).as(crit.get("id") + ": " + crit.get("detail")).isTrue();
        }
        JsonNode first = v.get(base + "/releases").json().get(0);
        assertThat(first.get("status").asString()).isEqualTo("CANDIDATE");
        assertThat(first.get("commitSha").asString()).isEqualTo(head);
        assertThat(first.get("key").asString()).endsWith("-R1");
        assertThat(v.get(base + "/stage-status").json().get("stages").findValuesAsString("status")).contains("TESTING_COMPLETE",
                "SECURITY_REVIEW_COMPLETE", "DEVELOPMENT_COMPLETE", "DOCUMENTATION_COMPLETE");
        assertThat(c.post(base + "/releases", Map.of()).status()).as("one open release").isIn(409, 422);

        // The package (FR-RLS-005): manifest, source, build output, documents and reports, with checksums.
        JsonNode detail = v.get("/api/v1/releases/" + first.get("id").asString()).json();
        JsonNode manifest = detail.get("manifest");
        assertThat(manifest.toString()).contains(head).contains("REL-13");
        List<String> kinds = detail.get("artifacts").findValuesAsString("kind");
        assertThat(kinds).contains("SOURCE", "BUILD", "DOCUMENT", "REPORT", "MANIFEST");
        TestHttp.Response pkg = v.get("/api/v1/releases/" + first.get("id").asString() + "/package");
        assertThat(pkg.status()).isEqualTo(200);
        byte[] zipBytes = v.download("/api/v1/releases/" + first.get("id").asString() + "/package");
        // FR-AUD-001: each download of a release package is audited.
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'RELEASE_PACKAGE_DOWNLOADED'").query(Long.class)
                .single()).isEqualTo(2);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(zipBytes)))
                .isEqualTo(pkg.header("X-Checksum-SHA256")).isEqualTo(first.get("packageSha256").asString());
        Set<String> entries = new java.util.HashSet<>();
        String manifestInZip = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                entries.add(e.getName());
                if (e.getName().equals("manifest.json")) {
                    manifestInZip = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        assertThat(entries).contains("manifest.json", "reports/test-results.json", "reports/security-assessment.json",
                "reports/requirements-traceability.csv", "reports/release-criteria.json", "reports/deployment-verification.log");
        assertThat(entries).anyMatch(n -> n.startsWith("source/") && n.endsWith("-source.zip"));
        assertThat(entries).anyMatch(n -> n.startsWith("documents/") && n.endsWith(".pdf"));
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(manifestInZip.getBytes(StandardCharsets.UTF_8))))
                .isEqualTo(first.get("manifestSha256").asString());

        // --- Final release approval (FR-RLS-004): changes requested supersede the candidate and send the project back.
        String approval = pendingFinalRelease(o, base);
        assertThat(approval).isNotNull();
        assertThat(c.post("/api/v1/approvals/" + approval + "/decision", Map.of("decision", "APPROVED")).status()).isEqualTo(403);
        assertThat(o.post("/api/v1/approvals/" + approval + "/decision", Map.of("decision", "CHANGES_REQUESTED", "comment",
                "Label it 1.0.0")).status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30)).until(() -> projects.find(project).orElseThrow().state() == ProjectState.IN_PROGRESS);
        JsonNode superseded = v.get("/api/v1/releases/" + first.get("id").asString()).json().get("release");
        assertThat(superseded.get("status").asString()).isEqualTo("SUPERSEDED");
        assertThat(superseded.get("detail").asString()).contains("CHANGES_REQUESTED").contains("Label it 1.0.0");
        // Not prepared again automatically at the same commit; a contributor prepares it with a label.
        assertThat(readiness(o, base).get("openRelease").isNull()).isTrue();
        assertThat(c.post(base + "/releases", Map.of("label", "1.0.0; rm -rf /")).status()).isEqualTo(400);
        TestHttp.Response second = c.post(base + "/releases", Map.of("label", "1.0.0"));
        assertThat(second.status()).as(second.body()).isEqualTo(202);
        assertThat(second.json().get("key").asString()).endsWith("-R2");
        awaitState(o, base, project, ProjectState.READY_FOR_RELEASE);
        String approval2 = pendingFinalRelease(o, base);
        assertThat(approval2).isNotNull().isNotEqualTo(approval);
        assertThat(o.post("/api/v1/approvals/" + approval2 + "/decision", Map.of("decision", "APPROVED", "comment", "Ship it"))
                .status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30)).until(() -> projects.find(project).orElseThrow().state() == ProjectState.RELEASED);
        JsonNode released = v.get("/api/v1/releases/" + second.json().get("id").asString()).json().get("release");
        assertThat(released.get("status").asString()).isEqualTo("RELEASED");
        assertThat(released.get("label").asString()).isEqualTo("1.0.0");
        assertThat(released.get("releasedAt").isNull()).isFalse();
        assertThat(readiness(v, base).get("projectState").asString()).isEqualTo("RELEASED");
        assertThat(adm.get("/api/v1/releases/" + second.json().get("id").asString()).status()).as("admin read").isEqualTo(200);

        // A defect found after the release names it (DATA-11).
        TestHttp.Response defect = o.post(base + "/defects", Map.of("title", "Search ignores accents", "description", "Café not found",
                "severity", "LOW", "stepsToReproduce", "Search for café", "expected", "Café", "actual", "Nothing",
                "environment", "Chromium", "requirementKeys", List.of("FR-001")));
        assertThat(defect.status()).as(defect.body()).isEqualTo(201);
        TestHttp.Response link = o.post("/api/v1/defects/" + defect.json().get("id").asString() + "/links", Map.of("type", "RELEASE",
                "target", released.get("key").asString().toLowerCase(java.util.Locale.ROOT)));
        assertThat(link.status()).as(link.body()).isEqualTo(201);
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.RELEASED);

        // The audit trail and the trace links (DATA-11) of the release.
        Map<String, Long> events = new HashMap<>();
        jdbc.sql("SELECT event_type, count(*) FROM audit_log WHERE project_id = :p AND event_type IN ('RELEASE_CRITERIA_EVALUATED',"
                + "'STAGE_STATUS_REACHED','RELEASE_PREPARATION_STARTED','RELEASE_CANDIDATE_RECORDED','READY_FOR_RELEASE',"
                + "'RELEASE_NOT_APPROVED','RELEASED','RELEASE_DEVIATION_RECORDED','RELEASE_DEVIATION_WITHDRAWN',"
                + "'DEPLOYMENT_VERIFICATION_STARTED') GROUP BY event_type").param("p", project)
                .query((rs, n) -> events.put(rs.getString(1), rs.getLong(2))).list();
        assertThat(events).containsKeys("RELEASE_CRITERIA_EVALUATED", "STAGE_STATUS_REACHED", "RELEASE_CANDIDATE_RECORDED",
                "RELEASE_NOT_APPROVED", "RELEASED", "DEPLOYMENT_VERIFICATION_STARTED");
        assertThat(events.get("READY_FOR_RELEASE")).isEqualTo(2);
        assertThat(events.get("RELEASE_PREPARATION_STARTED")).isEqualTo(2);
        JsonNode links = v.get(base + "/trace-links").json();
        List<String> rel = new ArrayList<>();
        links.forEach(l -> {
            if ("RELEASE".equals(l.get("fromType").asString())) {
                rel.add(l.get("toType").asString());
            }
        });
        assertThat(rel).contains("COMMIT", "BASELINE", "DOCUMENT_VERSION");
        // Releases are never deleted and their artifacts never changed (D-182).
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM releases WHERE project_id = :p")
                .param("p", project).update()).rootCause().hasMessageContaining("permission denied");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE release_artifacts SET sha256 = 'x'").update())
                .rootCause().hasMessageContaining("permission denied");
    }

    @Test
    @Tag("REL-15") @Tag("BR-42") @Tag("BR-40")
    void aLimitedScopeProjectIsNeverReadyForRelease() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.ARCHITECT, null);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("ARCHITECTURE"), 3);
        String base = "/api/v1/projects/" + project;
        plan(o, project, List.of("ARCHITECTURE"));
        SIM.script(architectTurns().toArray(String[]::new));
        assertThat(o.post(base + "/preflight/confirm", Map.of()).status()).isEqualTo(200);
        fx.awaitExecution(o, project, "completed", e -> status(e, "COMPLETED"));
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.DELIVERED_LIMITED_SCOPE);
        JsonNode r = readiness(o, base);
        assertThat(r.get("ready").asBoolean()).isFalse();
        assertThat(r.get("preparable").asBoolean()).isFalse();
        assertThat(criteria(r).get("REL-15").get("detail").asString()).contains("Not performed").contains("DEVELOPMENT");
        assertThat(r.get("requiredDocuments").toString()).contains("SDD").doesNotContain("TEST_PLAN");
        TestHttp.Response prepare = o.post(base + "/releases", Map.of());
        assertThat(prepare.status()).as(prepare.body()).isIn(403, 422);
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.DELIVERED_LIMITED_SCOPE);
        assertThat(o.get(base + "/releases").json()).isEmpty();
    }
}
