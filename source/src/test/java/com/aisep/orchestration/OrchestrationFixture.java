package com.aisep.orchestration;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.ContentScope;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.requirements.application.ClarificationService.Coverage;
import com.aisep.requirements.domain.AnalysisLens;
import com.aisep.requirements.domain.GapCategory;
import com.aisep.scm.ZipFixtures;
import com.aisep.testsupport.TestHttp;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import tools.jackson.databind.JsonNode;

/**
 * Brings projects to the point where orchestration can start: an approved model for every agent,
 * an approved requirements baseline, approved cloud opt-ins and an imported local repository.
 */
public final class OrchestrationFixture {

    private final int port;
    private final AiCatalogService catalog;
    private final AgentDefinitionService definitions;
    private final OptInService optIns;
    private final ProjectLifecycle lifecycle;
    private final ProjectDirectory projects;
    private final ClarificationService clarification;

    public OrchestrationFixture(int port, AiCatalogService catalog, AgentDefinitionService definitions, OptInService optIns,
            ProjectLifecycle lifecycle, ProjectDirectory projects, ClarificationService clarification) {
        this.port = port;
        this.catalog = catalog;
        this.definitions = definitions;
        this.optIns = optIns;
        this.lifecycle = lifecycle;
        this.projects = projects;
        this.clarification = clarification;
    }

    public TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    /** Approves {@code model} with a price and assigns it to every agent role (once per database). */
    public void assignModel(UUID admin, String model) {
        if (definitions.active(AgentRole.ORCHESTRATOR).modelId() != null
                && model.equals(definitions.active(AgentRole.ORCHESTRATOR).modelId())) {
            return;
        }
        catalog.approve(admin, model, "Orchestration model", 200_000, 64_000, false);
        catalog.addPrice(admin, model, "USD", new BigDecimal("3"), new BigDecimal("15"), new BigDecimal("3.75"),
                new BigDecimal("0.3"), Instant.now().minus(1, ChronoUnit.HOURS));
        for (AgentRole role : AgentRole.values()) {
            var seeded = definitions.active(role);
            definitions.createVersion(admin, role, new AgentDefinitionService.NewVersion(seeded.systemPrompt(),
                    seeded.allowedTools(), model, 30, 4000, 120, "assign model"), true);
        }
    }

    public static List<Coverage> fullCoverage() {
        List<Coverage> c = new ArrayList<>();
        for (GapCategory g : GapCategory.values()) {
            c.add(new Coverage(g.name(), "COVERED", ""));
        }
        for (AnalysisLens l : AnalysisLens.values()) {
            c.add(new Coverage(l.name(), "COVERED", ""));
        }
        return c;
    }

    /**
     * A project with an approved baseline (FR-001 and FR-002), approved REQ_DOCS and SOURCE_CODE
     * opt-ins, the given scope and mode, and an imported local repository.
     */
    public UUID readyProject(UUID admin, UserSummary owner, TestHttp o, String mode, List<String> scope, int cycleLimit) {
        return readyProject(admin, owner, o, mode, scope, cycleLimit,
                new ZipFixtures().file("README.md", "# Shop\n").file(".gitignore", "target/\n").bytes());
    }

    public UUID readyProject(UUID admin, UserSummary owner, TestHttp o, String mode, List<String> scope, int cycleLimit,
            byte[] zip) {
        return readyProject(admin, owner, o, mode, scope, cycleLimit, zip, List.of(
                new String[] {"FUNCTIONAL", "Customers can register with an e-mail address."},
                new String[] {"FUNCTIONAL", "Registered customers can sign in."}), List.of("bash test.sh"));
    }

    /** As above with the given requirements ({type, text}, keys FR-001… in order) and test commands. */
    public UUID readyProject(UUID admin, UserSummary owner, TestHttp o, String mode, List<String> scope, int cycleLimit,
            byte[] zip, List<String[]> requirements, List<String> testCommands) {
        JsonNode p = o.post("/api/v1/projects", Map.of("name", "Orc " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", mode, "repositoryMode", "LOCAL")).json();
        UUID id = UUID.fromString(p.get("id").asString());
        long version = p.get("settings").get("version").asLong();
        TestHttp.Response s = o.send("PUT", "/api/v1/projects/" + id + "/settings", Map.of("targetScope", scope,
                "buildCommands", List.of("bash build.sh"), "testCommands", testCommands, "cycleLimit", cycleLimit),
                "If-Match", "\"" + version + "\"");
        assertThat(s.status()).as(s.body()).isEqualTo(200);
        lifecycle.transition(id, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "test");
        for (String[] req : requirements) {
            TestHttp.Response r = o.post("/api/v1/projects/" + id + "/requirements", Map.of("type", req[0], "text", req[1],
                    "priority", "MUST", "acceptanceCriteria", "Given a visitor, when they act, then it works"));
            assertThat(r.status()).as(r.body()).isEqualTo(201);
        }
        clarification.submitQuestionnaire(owner.id(), id, null, fullCoverage(), List.of());
        JsonNode draft = o.post("/api/v1/projects/" + id + "/baseline-draft", Map.of("summary", "Baseline")).json();
        TestHttp.Response decided = o.post("/api/v1/approvals/" + draft.get("approvalId").asString() + "/decision",
                Map.of("decision", "APPROVED"));
        assertThat(decided.status()).as(decided.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(15)).until(() -> projects.find(id).orElseThrow().state() == ProjectState.BASELINED);
        int disclosure = optIns.currentDisclosure().version();
        for (ContentScope scopeName : List.of(ContentScope.REQ_DOCS, ContentScope.SOURCE_CODE)) {
            UUID optIn = optIns.request(owner.id(), id, scopeName, disclosure).optInId();
            optIns.approve(admin, optIn, disclosure, null);
        }
        TestHttp.Response imported = o.postBytes("/api/v1/projects/" + id + "/repository/import?kind=ZIP&name=src.zip", zip,
                "application/octet-stream");
        assertThat(imported.status()).as(imported.body()).isEqualTo(201);
        return id;
    }

    public JsonNode execution(TestHttp http, UUID project) {
        return http.get("/api/v1/projects/" + project + "/execution").json();
    }

    /** Waits until the execution view satisfies {@code done}; returns the last view. */
    public JsonNode awaitExecution(TestHttp http, UUID project, String alias, Predicate<JsonNode> done) {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        JsonNode last;
        while (true) {
            last = execution(http, project);
            if (done.test(last)) {
                return last;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + alias + "; execution: " + last + "; plan: "
                        + http.get("/api/v1/projects/" + project + "/plan").body());
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    public static boolean status(JsonNode execution, String status) {
        JsonNode state = execution.get("state");
        return state != null && !state.isNull() && status.equals(state.get("status").asString());
    }

    public static boolean waitingFor(JsonNode execution, String checkpoint) {
        JsonNode state = execution.get("state");
        return state != null && !state.isNull() && "WAITING_APPROVAL".equals(state.get("status").asString())
                && checkpoint.equals(state.path("pendingCheckpoint").asString(""));
    }

    public static String stage(JsonNode execution, String stage) {
        for (JsonNode s : execution.get("stages")) {
            if (stage.equals(s.get("stage").asString())) {
                return s.get("status").asString();
            }
        }
        return "NONE";
    }

    public void awaitSessionDone(TestHttp http, String sessionId) {
        await().atMost(Duration.ofSeconds(30)).alias("session " + sessionId).until(() -> List.of("COMPLETED", "FAILED",
                "CANCELLED", "CANCELLED_PERMISSION", "BLOCKED_OPT_IN", "STEP_LIMIT")
                .contains(http.get("/api/v1/agent-sessions/" + sessionId).json().get("status").asString()));
    }
}
