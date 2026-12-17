package com.aisep.orchestration;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.aisep.orchestration.OrchestrationFixture.stage;
import static com.aisep.orchestration.OrchestrationFixture.status;
import static com.aisep.orchestration.OrchestrationFixture.waitingFor;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.testsupport.AnthropicSimulator;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.util.ArrayList;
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
 * The orchestration engine end to end with the simulated Anthropic API (FR-ORC, FR-AGT-001..005,
 * BR-24): the Orchestrator proposes, the engine validates and schedules stage by stage, checkpoints
 * follow the autonomy mode, stages outside the target scope are recorded as not performed, a
 * missing capability for an in-scope stage pauses the project, the fix loop stops at its limit and a
 * Developer's architecture change request goes to the Architect first.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class OrchestrationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("orchestration");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
    private static final String MODEL = "orchestration-model-1";
    private static final AnthropicSimulator SIM = new AnthropicSimulator(API, MODEL);

    static {
        API.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.ai.anthropic-api-key", "sk-ant-test-orchestration-0000000000");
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
    @Autowired JdbcClient jdbc;
    @Autowired com.aisep.orchestration.api.FixLoop fixLoop;
    @Autowired java.util.List<com.aisep.documents.spi.DocumentSource> documentSources;
    @Autowired java.util.List<com.aisep.traceability.spi.TraceSource> traceSources;

    private OrchestrationFixture fx;
    private UserSummary admin;

    @BeforeEach
    void setUp() {
        fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        admin = newUser(accounts, Role.ADMIN, false, false);
        fx.assignModel(admin.id(), MODEL);
    }

    private static Map<String, Object> task(String key, String stage, List<String> deps) {
        return Map.of("key", key, "title", "Work for " + stage, "description", "Do the " + stage.toLowerCase() + " work",
                "stage", stage, "dependsOn", deps, "requirementKeys", List.of("FR-001"));
    }

    private void plan(TestHttp o, UUID project, String... extraTurns) {
        List<String> turns = new ArrayList<>(List.of(extraTurns));
        turns.add(SIM.finalTurn("Plan proposed."));
        SIM.script(turns.toArray(String[]::new));
        TestHttp.Response r = o.send("POST", "/api/v1/projects/" + project + "/plans", Map.of("goal", "Build registration"),
                "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(r.status()).as(r.body()).isEqualTo(202);
        fx.awaitSessionDone(o, r.json().get("sessionId").asString());
    }

    private String architectTurns(String prefix) {
        return SIM.toolTurn(prefix + "1", "submit_architecture", Map.of("artifactType", "SYSTEM_CONTEXT",
                "title", "System context", "content", "# Context\nCustomers use the shop.",
                "basis", List.of(Map.of("statement", "Customers register", "classification", "CONFIRMED_REQUIREMENT",
                        "requirementKeys", List.of("FR-001")), Map.of("statement", "E-mail delivery is available",
                        "classification", "ASSUMPTION"))));
    }

    private void decide(TestHttp o, JsonNode execution, String decision, String comment) {
        String approval = execution.get("state").get("pendingApprovalId").asString();
        TestHttp.Response r = o.post("/api/v1/approvals/" + approval + "/decision", Map.of("decision", decision, "comment", comment));
        assertThat(r.status()).as(r.body()).isEqualTo(200);
    }

    private static JsonNode taskByKind(JsonNode plan, String kind) {
        JsonNode found = null;
        for (JsonNode t : plan.get("tasks")) {
            if (kind.equals(t.get("kind").asString())) {
                found = t;
            }
        }
        assertThat(found).as(kind + " task in " + plan).isNotNull();
        return found;
    }

    @Test
    @Tag("FR-ORC-001") @Tag("FR-ORC-002") @Tag("FR-ORC-003") @Tag("FR-ORC-006") @Tag("FR-ORC-014") @Tag("FR-ORC-015")
    @Tag("FR-AGT-001") @Tag("FR-AGT-002") @Tag("FR-AGT-003") @Tag("FR-AGT-005")
    void anApprovalBasedRunGoesStageByStageThroughCheckpointsAndTheFixLoopLimit() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.ARCHITECT, null);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "APPROVAL_BASED", List.of("ARCHITECTURE", "DEVELOPMENT"), 1);

        // The Orchestrator proposes; the platform validates (ADR-07): a TESTING task is out of scope.
        plan(o, project,
                SIM.toolTurn("p1", "propose_plan", Map.of("goal", "Registration", "tasks", List.of(
                        task("A1", "ARCHITECTURE", List.of()), task("X1", "TESTING", List.of("A1"))))),
                SIM.toolTurn("p2", "propose_plan", Map.of("goal", "Registration", "summary", "Design, then build",
                        "tasks", List.of(task("A1", "ARCHITECTURE", List.of()), task("D1", "DEVELOPMENT", List.of("A1"))))));
        JsonNode calls = o.get("/api/v1/agent-sessions/" + jdbc.sql("SELECT id FROM agent_sessions WHERE project_id = :p")
                .param("p", project).query(UUID.class).single() + "/tool-calls").json();
        assertThat(calls.get(0).get("error").asBoolean()).isTrue();
        assertThat(calls.get(0).get("result").asString()).contains("Plan not accepted").contains("TESTING");
        assertThat(calls.get(1).get("result").asString()).contains("Plan v1 accepted");
        JsonNode plan = o.get("/api/v1/projects/" + project + "/plan").json();
        assertThat(plan.get("tasks")).hasSize(2);
        assertThat(plan.get("tasks").get(1).get("key").asString()).isEqualTo("T-2");
        assertThat(plan.get("tasks").get(1).get("dependsOn").get(0).asString()).isEqualTo("T-1");
        assertThat(plan.get("tasks").get(1).get("capability").asString()).isEqualTo("DEVELOPER");

        JsonNode pre = o.get("/api/v1/projects/" + project + "/preflight").json();
        assertThat(pre.get("canStart").asBoolean()).isTrue();
        assertThat(pre.get("stages").get(0).get("status").asString()).isEqualTo("AVAILABLE");
        assertThat(pre.get("stages").get(2).get("status").asString()).isEqualTo("NOT_IN_SCOPE");

        // Architecture, then its checkpoint.
        SIM.script(architectTurns("a"),
                SIM.toolTurn("a2", "submit_diagram", Map.of("key", "system-context", "title", "Context", "format", "PLANTUML",
                        "source", "@startuml\nactor Customer\n@enduml")),
                SIM.toolTurn("a3", "submit_adr", Map.of("title", "Use a modular monolith", "status", "ACCEPTED",
                        "context", "Small team", "decision", "One deployable", "alternatives", "Microservices",
                        "consequences", "Simple operations", "requirementKeys", List.of("FR-001"))),
                SIM.finalTurn("Architecture delivered."));
        assertThat(o.post("/api/v1/projects/" + project + "/preflight/confirm", Map.of()).status()).isEqualTo(200);
        JsonNode ex = fx.awaitExecution(o, project, "architecture checkpoint", e -> waitingFor(e, "ARCHITECTURE"));
        assertThat(stage(ex, "TESTING")).isEqualTo("NOT_PERFORMED");
        assertThat(stage(ex, "ARCHITECTURE")).isEqualTo("IN_PROGRESS");
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.AWAITING_APPROVAL);
        JsonNode arch = o.get("/api/v1/projects/" + project + "/architecture").json();
        assertThat(arch.get("artifacts")).hasSize(1);
        assertThat(arch.get("diagrams")).hasSize(1);
        assertThat(arch.get("adrs").get(0).get("key").asString()).isEqualTo("ADR-001");

        // Development starts with the implementation plan and its checkpoint (FR-AGT-005).
        SIM.script(SIM.toolTurn("d1", "submit_implementation_plan", Map.of("summary", "Two steps", "items", List.of(
                        Map.of("key", "I1", "title", "Registration form", "requirementKeys", List.of("FR-001"))))),
                SIM.finalTurn("Plan submitted."));
        decide(o, ex, "APPROVED", "Good design");
        ex = fx.awaitExecution(o, project, "development plan checkpoint", e -> waitingFor(e, "DEVELOPMENT_PLAN"));
        assertThat(stage(ex, "ARCHITECTURE")).isEqualTo("COMPLETE");
        JsonNode impl = o.get("/api/v1/projects/" + project + "/implementation-plan").json();
        assertThat(impl.get("items").get(0).get("requirementKeys").get(0).asString()).isEqualTo("FR-001");

        SIM.script(SIM.toolTurn("w1", "write_file", Map.of("path", "src/register.txt", "content", "register\n")),
                SIM.toolTurn("w2", "commit_changes", Map.of("message", "Add registration", "branch", "aisep/registration")),
                SIM.finalTurn("Registration implemented."));
        decide(o, ex, "APPROVED", "");
        ex = fx.awaitExecution(o, project, "development completion", e -> waitingFor(e, "DEVELOPMENT_COMPLETION"));
        String firstCompletion = ex.get("state").get("pendingApprovalId").asString();

        // Changes requested: a rework task in the same stage, counted as cycle 1 (FR-ORC-014).
        SIM.script(SIM.finalTurn("Reworked."));
        decide(o, ex, "CHANGES_REQUESTED", "Validate the e-mail address");
        ex = fx.awaitExecution(o, project, "second completion", e -> waitingFor(e, "DEVELOPMENT_COMPLETION")
                && !firstCompletion.equals(e.get("state").get("pendingApprovalId").asString()));
        JsonNode rework = taskByKind(o.get("/api/v1/projects/" + project + "/plan").json(), "REWORK");
        assertThat(rework.get("status").asString()).isEqualTo("DONE");
        assertThat(rework.get("cycle").asInt()).isEqualTo(1);
        assertThat(rework.get("description").asString()).contains("Validate the e-mail address");
        assertThat(ex.get("state").get("fixCycles").asInt()).isEqualTo(1);

        // A second round would exceed the limit of 1: the Owner decides.
        decide(o, ex, "CHANGES_REQUESTED", "Still not right");
        ex = fx.awaitExecution(o, project, "limit pause", e -> status(e, "PAUSED"));
        assertThat(ex.get("state").get("pauseReason").asString()).contains("limit of 1");
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.PAUSED_BLOCKED);

        // Raising the limit and resuming asks for the completion review again; approval finishes the scope.
        JsonNode settings = o.get("/api/v1/projects/" + project + "/settings").json();
        assertThat(o.send("PUT", "/api/v1/projects/" + project + "/settings", Map.of("targetScope", List.of("ARCHITECTURE",
                "DEVELOPMENT"), "buildCommands", List.of("bash build.sh"), "testCommands", List.of("bash test.sh"), "cycleLimit", 2),
                "If-Match", "\"" + settings.get("version").asLong() + "\"").status()).isEqualTo(200);
        assertThat(o.post("/api/v1/projects/" + project + "/execution/resume", Map.of()).status()).isEqualTo(200);
        ex = fx.awaitExecution(o, project, "third completion", e -> waitingFor(e, "DEVELOPMENT_COMPLETION"));
        decide(o, ex, "APPROVED", "");
        ex = fx.awaitExecution(o, project, "completed", e -> status(e, "COMPLETED"));
        assertThat(stage(ex, "DEVELOPMENT")).isEqualTo("COMPLETE");
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.DELIVERED_LIMITED_SCOPE);

        JsonNode summary = o.get("/api/v1/projects/" + project + "/delivery-summary").json();
        assertThat(summary.get("performed").toString()).contains("ARCHITECTURE").contains("DEVELOPMENT");
        assertThat(summary.get("notPerformed").toString()).contains("TESTING: Outside the target scope")
                .contains("SECURITY_REVIEW").contains("DOCUMENTATION");
        assertThat(summary.get("evidence").get("repositoryHead").asString()).hasSize(40);
        assertThat(summary.get("evidence").get("architecturePackageHash").asString()).hasSize(64);
        assertThat(summary.get("releaseNote").asString()).contains("Limited scope");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE project_id = :p AND event_type IN ('EXECUTION_STARTED',"
                + "'TASK_STARTED','STAGE_COMPLETED','EXECUTION_COMPLETED')").param("p", project).query(Long.class).single())
                .isGreaterThanOrEqualTo(7);

        // The orchestration records documents and trace links are built from (M15, D-176, D-180).
        var source = documentSources.stream().filter(d -> d.datasets().contains("orchestration.plan")).findFirst().orElseThrow();
        for (String name : List.of("orchestration.plan", "orchestration.progress", "orchestration.implementation_plan",
                "orchestration.delivery")) {
            var d = source.dataset(project, name).orElseThrow();
            assertThat(d.available()).as(name + ": " + d.unavailableReason()).isTrue();
            assertThat(d.empty()).as(name).isFalse();
        }
        assertThat(source.dataset(project, "orchestration.plan").orElseThrow().rows()).isNotEmpty();
        assertThat(source.dataset(project, "orchestration.implementation_plan").orElseThrow().text()).isEqualTo("Two steps");
        assertThat(source.dataset(project, "orchestration.delivery").orElseThrow().rows().toString()).contains("releaseNote");
        assertThat(source.dataset(project, "nothing")).isEmpty();
        assertThat(source.dataset(UUID.randomUUID(), "orchestration.plan").orElseThrow().available()).isFalse();
        var trace = traceSources.stream().filter(t -> t.getClass().getSimpleName().startsWith("Orchestration")).findFirst()
                .orElseThrow();
        assertThat(trace.links(project)).anyMatch(l -> l.fromType().equals("TASK") && l.toType().equals("JOB"));
        assertThat(trace.nodes(project)).isNotEmpty();
    }

    @Test
    @Tag("BR-03") @Tag("FR-ORC-005") @Tag("BR-06") @Tag("FR-ORC-004") @Tag("BR-22")
    void aMissingCapabilityForAnInScopeStagePausesUntilTheScopeIsNarrowed() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.ARCHITECT, null);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        TestHttp o = fx.login(owner);
        // No planning before the baseline (BR-22).
        String draft = o.post("/api/v1/projects", Map.of("name", "Early", "autonomyMode", "AUTONOMOUS", "repositoryMode", "LOCAL"))
                .json().get("id").asString();
        TestHttp.Response early = o.send("POST", "/api/v1/projects/" + draft + "/plans", Map.of("goal", "Too early"),
                "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(early.status()).isIn(403, 422);
        assertThat(jdbc.sql("SELECT count(*) FROM agent_sessions WHERE project_id = :p").param("p", UUID.fromString(draft))
                .query(Long.class).single()).isZero();
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("ARCHITECTURE", "DEVELOPMENT"), 3);
        plan(o, project, SIM.toolTurn("p1", "propose_plan", Map.of("goal", "Registration", "tasks", List.of(
                task("A1", "ARCHITECTURE", List.of()), task("D1", "DEVELOPMENT", List.of("A1"))))));
        capabilities.revoke(admin.id(), owner.id(), Capability.DEVELOPER, "test");

        JsonNode pre = o.get("/api/v1/projects/" + project + "/preflight").json();
        assertThat(pre.get("stages").get(1).get("status").asString()).isEqualTo("UNAVAILABLE_CAPABILITY");
        assertThat(pre.get("canStart").asBoolean()).isTrue();
        SIM.script(architectTurns("a"), SIM.finalTurn("Architecture delivered."));
        o.post("/api/v1/projects/" + project + "/preflight/confirm", Map.of());
        JsonNode ex = fx.awaitExecution(o, project, "blocked", e -> status(e, "PAUSED"));
        assertThat(stage(ex, "ARCHITECTURE")).isEqualTo("COMPLETE");
        assertThat(stage(ex, "DEVELOPMENT")).isEqualTo("BLOCKED");
        assertThat(ex.get("state").get("pauseReason").asString()).contains("DEVELOPER capability");
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.PAUSED_BLOCKED);
        assertThat(jdbc.sql("SELECT count(*) FROM agent_sessions WHERE project_id = :p AND role = 'DEVELOPER'")
                .param("p", project).query(Long.class).single()).as("no Developer agent ran").isZero();

        JsonNode settings = o.get("/api/v1/projects/" + project + "/settings").json();
        o.send("PUT", "/api/v1/projects/" + project + "/settings", Map.of("targetScope", List.of("ARCHITECTURE"),
                "buildCommands", List.of(), "testCommands", List.of(), "cycleLimit", 3),
                "If-Match", "\"" + settings.get("version").asLong() + "\"");
        assertThat(o.post("/api/v1/projects/" + project + "/execution/resume", Map.of()).status()).isEqualTo(200);
        ex = fx.awaitExecution(o, project, "limited delivery", e -> status(e, "COMPLETED"));
        assertThat(stage(ex, "DEVELOPMENT")).isEqualTo("NOT_PERFORMED");
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.DELIVERED_LIMITED_SCOPE);
        JsonNode t = o.get("/api/v1/projects/" + project + "/plan").json().get("tasks").get(1);
        assertThat(t.get("status").asString()).isEqualTo("CANCELLED");
    }

    @Test
    @Tag("BR-24") @Tag("FR-AGT-004") @Tag("FR-ARC-010")
    void aDevelopersArchitectureChangeRequestGoesToTheArchitectBeforeDevelopmentFinishes() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.ARCHITECT, null);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("ARCHITECTURE", "DEVELOPMENT"), 3);
        plan(o, project, SIM.toolTurn("p1", "propose_plan", Map.of("goal", "Registration", "tasks", List.of(
                task("A1", "ARCHITECTURE", List.of()), task("D1", "DEVELOPMENT", List.of("A1"))))));
        SIM.script(architectTurns("a"), SIM.finalTurn("Architecture delivered."),
                SIM.toolTurn("d1", "submit_implementation_plan", Map.of("summary", "One step", "items", List.of(
                        Map.of("key", "I1", "title", "Form", "requirementKeys", List.of("FR-001"))))),
                SIM.finalTurn("Planned."),
                SIM.toolTurn("w1", "submit_architecture", Map.of("artifactType", "SYSTEM_CONTEXT", "title", "Changed",
                        "content", "x", "basis", List.of(Map.of("statement", "s", "classification", "ASSUMPTION")))),
                SIM.toolTurn("w2", "propose_architecture_change", Map.of("title", "Need a mail queue",
                        "description", "Synchronous e-mail sending blocks registration", "affected", List.of("SYSTEM_CONTEXT"))),
                SIM.finalTurn("Waiting for the architecture decision."));
        // The assessment may start while the Developer's session is still finishing.
        SIM.alsoScript("Assess ACR-001",
                SIM.toolTurn("r1", "read_architecture", Map.of("part", "change_requests")),
                SIM.toolTurn("r2", "resolve_architecture_change", Map.of("key", "ACR-001", "accepted", true,
                        "resolution", "Added a mail queue")),
                SIM.finalTurn("Change assessed."));
        o.post("/api/v1/projects/" + project + "/preflight/confirm", Map.of());
        JsonNode ex = fx.awaitExecution(o, project, "completed", e -> status(e, "COMPLETED"));
        assertThat(stage(ex, "ARCHITECTURE")).isEqualTo("COMPLETE");

        JsonNode tasks = o.get("/api/v1/projects/" + project + "/plan").json();
        JsonNode assessment = taskByKind(tasks, "ASSESSMENT");
        assertThat(assessment.get("title").asString()).startsWith("Assess ACR-001");
        assertThat(assessment.get("capability").asString()).isEqualTo("ARCHITECT");
        assertThat(assessment.get("status").asString()).isEqualTo("DONE");
        JsonNode devCalls = o.get("/api/v1/agent-sessions/" + jdbc.sql("SELECT id FROM agent_sessions WHERE project_id = :p "
                + "AND role = 'DEVELOPER' ORDER BY created_at DESC LIMIT 1").param("p", project).query(UUID.class).single()
                + "/tool-calls").json();
        assertThat(devCalls.get(0).get("decision").asString()).as("the Developer cannot change the architecture")
                .isEqualTo("DENIED");
        JsonNode acr = o.get("/api/v1/projects/" + project + "/architecture").json().get("changeRequests").get(0);
        assertThat(acr.get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(acr.get("resolution").asString()).isEqualTo("Added a mail queue");
    }

    @Test
    @Tag("FR-ORC-003") @Tag("FR-ORC-004") @Tag("FR-ORC-014")
    void testingChangesRequestedRunAFixAndARetestAndARejectedCheckpointPauses() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), owner.id(), Capability.TESTER, null);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "APPROVAL_BASED", List.of("DEVELOPMENT", "TESTING"), 3);
        assertThat(o.post("/api/v1/projects/" + project + "/execution/pause", Map.of()).status()).as("not started").isEqualTo(409);
        assertThat(o.post("/api/v1/projects/" + project + "/execution/resume", Map.of()).status()).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> fixLoop.requestFix(project, "Too early", "x", owner.id()))
                .hasMessageContaining("not started");
        plan(o, project,
                SIM.toolTurn("p1", "propose_plan", Map.of("goal", "Registration", "tasks", List.of(
                        task("D1", "DEVELOPMENT", List.of()), task("Q1", "TESTING", List.of("D1"))))),
                SIM.toolTurn("p2", "read_plan", Map.of()),
                SIM.toolTurn("p3", "delegate_task", Map.of("taskKey", "T-1")),
                SIM.toolTurn("p4", "request_checkpoint", Map.of("checkpoint", "DEVELOPMENT_PLAN", "summary", "Please review")));
        JsonNode calls = o.get("/api/v1/agent-sessions/" + jdbc.sql("SELECT id FROM agent_sessions WHERE project_id = :p")
                .param("p", project).query(UUID.class).single() + "/tool-calls").json();
        assertThat(calls.get(1).get("result").asString()).contains("plan v1").contains("T-2 [TESTING");
        assertThat(calls.get(2).get("error").asBoolean()).as("not running yet").isTrue();
        assertThat(calls.get(3).get("result").asString()).contains("Nothing to review yet");

        SIM.script(SIM.toolTurn("d1", "submit_implementation_plan", Map.of("summary", "One step", "items", List.of(
                Map.of("key", "I1", "title", "Form", "requirementKeys", List.of("FR-001"))))), SIM.finalTurn("Planned."));
        o.post("/api/v1/projects/" + project + "/preflight/confirm", Map.of());
        JsonNode ex = fx.awaitExecution(o, project, "plan checkpoint", e -> waitingFor(e, "DEVELOPMENT_PLAN"));
        assertThat(stage(ex, "ARCHITECTURE")).isEqualTo("NOT_PERFORMED");
        assertThat(o.post("/api/v1/projects/" + project + "/execution/pause", Map.of()).status()).as("waiting, not running")
                .isEqualTo(409);

        // A rejected checkpoint pauses; resuming asks for the review again.
        decide(o, ex, "REJECTED", "Not this plan");
        ex = fx.awaitExecution(o, project, "rejected pause", e -> status(e, "PAUSED"));
        assertThat(ex.get("state").get("pauseReason").asString()).contains("rejected");
        o.post("/api/v1/projects/" + project + "/execution/resume", Map.of());
        ex = fx.awaitExecution(o, project, "plan checkpoint again", e -> waitingFor(e, "DEVELOPMENT_PLAN"));

        SIM.script(SIM.finalTurn("Implemented."));
        decide(o, ex, "APPROVED", "");
        ex = fx.awaitExecution(o, project, "dev completion", e -> waitingFor(e, "DEVELOPMENT_COMPLETION"));
        SIM.script(SIM.finalTurn("Tested: one defect."));
        decide(o, ex, "APPROVED", "");
        ex = fx.awaitExecution(o, project, "testing completion", e -> waitingFor(e, "TESTING_COMPLETION"));
        assertThat(stage(ex, "DEVELOPMENT")).isEqualTo("COMPLETE");

        // Changes requested after testing: a FIX in development, then a retest (FR-ORC-014).
        SIM.script(SIM.finalTurn("Fixed."));
        decide(o, ex, "CHANGES_REQUESTED", "The e-mail check fails for plus addresses");
        ex = fx.awaitExecution(o, project, "dev completion after fix", e -> waitingFor(e, "DEVELOPMENT_COMPLETION"));
        JsonNode tasks = o.get("/api/v1/projects/" + project + "/plan").json();
        JsonNode fix = taskByKind(tasks, "FIX");
        assertThat(fix.get("description").asString()).contains("plus addresses");
        assertThat(fix.get("status").asString()).isEqualTo("DONE");
        assertThat(ex.get("state").get("fixCycles").asInt()).isEqualTo(1);
        SIM.script(SIM.finalTurn("Retested: all good."));
        decide(o, ex, "APPROVED", "");
        ex = fx.awaitExecution(o, project, "testing completion again", e -> waitingFor(e, "TESTING_COMPLETION"));
        JsonNode retest = taskByKind(o.get("/api/v1/projects/" + project + "/plan").json(), "REWORK");
        assertThat(retest.get("stage").asString()).isEqualTo("TESTING");
        assertThat(retest.get("status").asString()).isEqualTo("DONE");
        decide(o, ex, "APPROVED", "");
        ex = fx.awaitExecution(o, project, "completed", e -> status(e, "COMPLETED"));
        assertThat(stage(ex, "TESTING")).isEqualTo("COMPLETE");
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.DELIVERED_LIMITED_SCOPE);
    }

    @Test
    @Tag("FR-ORC-014") @Tag("FR-ORC-015") @Tag("FR-DEF-004")
    void aDefectRaisedByTheTesterSendsAFixToDevelopment() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), owner.id(), Capability.TESTER, null);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("DEVELOPMENT", "TESTING"), 3);
        plan(o, project, SIM.toolTurn("p1", "propose_plan", Map.of("goal", "Registration", "tasks", List.of(
                task("D1", "DEVELOPMENT", List.of()), task("Q1", "TESTING", List.of("D1"))))));
        SIM.script(SIM.toolTurn("d1", "submit_implementation_plan", Map.of("summary", "One step", "items", List.of(
                        Map.of("key", "I1", "title", "Form", "requirementKeys", List.of("FR-001"))))),
                SIM.finalTurn("Planned."), SIM.finalTurn("Implemented."), SIM.finalTurn("Done."), SIM.finalTurn("Done."),
                SIM.finalTurn("Done."), SIM.finalTurn("Done."), SIM.finalTurn("Done."));
        SIM.alsoScript("Task T-2 (TESTING)",
                SIM.toolTurn("q1", "create_defect", Map.of("severity", "HIGH", "title", "Plus addresses are rejected",
                        "requirementKeys", List.of("FR-001"), "actual", "a+b@example.com is refused")),
                SIM.finalTurn("Tested: one defect."));
        o.post("/api/v1/projects/" + project + "/preflight/confirm", Map.of());
        JsonNode ex = fx.awaitExecution(o, project, "completed", e -> status(e, "COMPLETED"));
        JsonNode fix = taskByKind(o.get("/api/v1/projects/" + project + "/plan").json(), "FIX");
        assertThat(fix.get("title").asString()).isEqualTo("Fix DEF-0001: Plus addresses are rejected");
        assertThat(fix.get("description").asString()).contains("move it to FIXED with the fix commit");
        assertThat(fix.get("status").asString()).isEqualTo("DONE");
        assertThat(ex.get("state").get("fixCycles").asInt()).isEqualTo(1);
        JsonNode summary = o.get("/api/v1/projects/" + project + "/delivery-summary").json();
        assertThat(summary.get("openDefects").get(0).get("key").asString()).isEqualTo("DEF-0001");
        assertThat(summary.get("openDefects").get(0).get("status").asString()).as("nobody fixed it in this script")
                .isEqualTo("NEW");
    }
}
