package com.aisep.requirements;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.ContentScope;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.domain.AnalysisLens;
import com.aisep.requirements.domain.GapCategory;
import com.aisep.testsupport.AnthropicSimulator;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The Requirements Analyst end to end with the simulated Anthropic API (FR-REQ-020..027): it reads
 * the uploaded document through its tool, submits requirements with sources, one consolidated
 * questionnaire and registers; invalid submissions come back to it as errors and save nothing.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class AnalystIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("analyst");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
    private static final String MODEL = "analyst-model-1";
    private static final AnthropicSimulator SIM = new AnthropicSimulator(API, MODEL);

    static {
        API.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.ai.anthropic-api-key", "sk-ant-test-analyst-000000000000");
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
    @Autowired ProjectDirectory projects;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private static List<Map<String, Object>> coverage(boolean complete) {
        List<Map<String, Object>> c = new ArrayList<>();
        for (GapCategory g : GapCategory.values()) {
            if (complete || g != GapCategory.BACKUP_RECOVERY) {
                c.add(Map.of("item", g.name(), "status", "COVERED", "note", ""));
            }
        }
        for (AnalysisLens l : AnalysisLens.values()) {
            c.add(Map.of("item", l.name(), "status", "COVERED", "note", ""));
        }
        return c;
    }

    private JsonNode awaitSession(TestHttp http, String sessionId) {
        AtomicReference<JsonNode> last = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(30)).alias("session " + sessionId).until(() -> {
            last.set(http.get("/api/v1/agent-sessions/" + sessionId).json());
            return List.of("COMPLETED", "FAILED", "CANCELLED", "CANCELLED_PERMISSION", "BLOCKED_OPT_IN")
                    .contains(last.get().get("status").asString());
        });
        return last.get();
    }

    @Test
    @Tag("BR-03") @Tag("FR-REQ-020") @Tag("FR-REQ-021") @Tag("FR-REQ-023") @Tag("FR-REQ-025") @Tag("FR-REQ-027") @Tag("FR-AI-017")
    void theAnalystExtractsRequirementsWithSourcesAndSubmitsOneQuestionnaire() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        catalog.approve(admin.id(), MODEL, "Analyst model", 200_000, 64_000, false);
        catalog.addPrice(admin.id(), MODEL, "USD", new BigDecimal("3"), new BigDecimal("15"), new BigDecimal("3.75"),
                new BigDecimal("0.3"), Instant.now().minus(1, ChronoUnit.HOURS));
        var seeded = definitions.active(AgentRole.REQUIREMENTS_ANALYST);
        definitions.createVersion(admin.id(), AgentRole.REQUIREMENTS_ANALYST, new AgentDefinitionService.NewVersion(
                seeded.systemPrompt(), seeded.allowedTools(), MODEL, 20, 4000, 120, "assign model"), true);

        TestHttp o = login(owner);
        UUID project = UUID.fromString(o.post("/api/v1/projects", Map.of("name", "Shop", "autonomyMode", "APPROVAL_BASED",
                "repositoryMode", "LOCAL")).json().get("id").asString());
        JsonNode doc = o.post("/api/v1/projects/" + project + "/documents/text", Map.of("title", "Shop vision",
                "markdown", "# Shop\n\nCustomers can pay by card. Orders are confirmed by e-mail.")).json();
        String documentId = doc.get("documentId").asString();
        int disclosure = optIns.currentDisclosure().version();
        UUID optIn = optIns.request(owner.id(), project, ContentScope.REQ_DOCS, disclosure).optInId();
        optIns.approve(admin.id(), optIn, disclosure, null);

        Map<String, Object> source = Map.of("documentId", documentId, "version", 1, "location", "section Shop");
        SIM.script(
                SIM.toolTurn("t1", "read_requirements", Map.of("part", "documents")),
                SIM.toolTurn("t2", "submit_extracted_requirements", Map.of("requirements", List.of(
                        Map.of("type", "FUNCTIONAL", "text", "Customers can pay by card.", "priority", "MUST",
                                "acceptanceCriteria", "A card payment completes an order", "sourceRefs", List.of(source)),
                        Map.of("type", "FUNCTIONAL", "text", "Orders are confirmed by e-mail.", "priority", "SHOULD",
                                "sourceRefs", List.of(source)),
                        Map.of("type", "FUNCTIONAL", "text", "Invented without a source.", "priority", "MUST",
                                "sourceRefs", List.of())))),
                SIM.toolTurn("t3", "submit_questionnaire", Map.of("coverage", coverage(false), "questions", List.of())),
                SIM.toolTurn("t4", "submit_questionnaire", AnthropicSimulator.json(Map.of("coverage", coverage(true), "questions", List.of(
                                Map.of("relatedRequirementKeys", List.of("FR-001"), "category", "INTEGRATION", "text",
                                        "Which payment provider should process card payments?", "reason",
                                        "The integration depends on it", "impact", "Payments cannot be designed",
                                        "priority", "MANDATORY", "suggestedAnswers", List.of("Stripe", "Adyen")),
                                Map.of("category", "BACKUP_RECOVERY", "lens", "OPERATIONS", "text",
                                        "How long must order data be retained?", "reason", "Backups and retention",
                                        "impact", "Compliance risk", "priority", "OPTIONAL")))),
                        "t5", "submit_registers", AnthropicSimulator.json(Map.of("entries", List.of(Map.of("register", "RISK",
                                "text", "Payment provider outage blocks sales", "attributes", Map.of("likelihood", "LOW")))))),
                SIM.finalTurn("Extracted 2 requirements and asked 2 questions."));
        TestHttp.Response started = o.send("POST", "/api/v1/projects/" + project + "/analysis", Map.of("mode", "EXTRACT"),
                "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        JsonNode session = awaitSession(o, started.json().get("sessionId").asString());
        assertThat(session.get("status").asString()).as(session.toString()).isEqualTo("COMPLETED");
        assertThat(session.get("role").asString()).isEqualTo("REQUIREMENTS_ANALYST");

        JsonNode calls = o.get("/api/v1/agent-sessions/" + session.get("id").asString() + "/tool-calls").json();
        assertThat(calls.get(0).get("result").asString()).contains("untrusted_data").contains("Customers can pay by card.");
        assertThat(calls.get(1).get("result").asString()).contains("Saved 2 requirement(s): FR-001, FR-002")
                .contains("Each extracted requirement needs at least one source reference");
        assertThat(calls.get(2).get("error").asBoolean()).isTrue();
        assertThat(calls.get(2).get("result").asString()).contains("Not saved").contains("BACKUP_RECOVERY");
        assertThat(calls.get(3).get("result").asString()).contains("Questionnaire saved: 2 question(s)");

        JsonNode reqs = o.get("/api/v1/projects/" + project + "/requirements").json();
        assertThat(reqs.size()).isEqualTo(2);
        assertThat(reqs.get(0).get("status").asString()).isEqualTo("PROPOSED");
        assertThat(reqs.get(0).get("sourceRefs").get(0).get("documentId").asString()).isEqualTo(documentId);
        assertThat(reqs.get(0).get("agentSessionId").asString()).isEqualTo(session.get("id").asString());
        JsonNode questions = o.get("/api/v1/projects/" + project + "/questionnaire").json();
        assertThat(questions.size()).isEqualTo(2);
        assertThat(questions.get(0).get("round").asString()).isEqualTo("Round 1");
        assertThat(o.get("/api/v1/projects/" + project + "/registers/RISK").json().size()).isEqualTo(1);
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.CLARIFICATION);

        // Answer, then ask for follow-ups: the Analyst links them to the parent and avoids repeats.
        String q1 = questions.get(0).get("id").asString();
        o.put("/api/v1/questions/" + q1 + "/answer", Map.of("answerText", "Stripe, but maybe Adyen later",
                "selectedOptions", List.of("Stripe"), "finalAnswer", true, "asAssumption", false));
        SIM.script(
                SIM.toolTurn("f1", "read_requirements", Map.of("part", "questions")),
                SIM.toolTurn("f2", "submit_followups", Map.of("followUps", List.of(
                        Map.of("category", "INTEGRATION", "text", "Must the design allow switching to Adyen later?",
                                "reason", "The answer mentions a possible switch", "impact", "Rework of payments",
                                "priority", "MANDATORY", "parentQuestionKey", "Q-001"),
                        Map.of("category", "BACKUP_RECOVERY", "text", "How long must the order data be retained?",
                                "reason", "r", "impact", "i", "priority", "OPTIONAL", "parentQuestionKey", "Q-001")))),
                SIM.toolTurn("f3", "submit_baseline_draft", Map.of("summary", "Too early")),
                SIM.finalTurn("One follow-up question added."));
        JsonNode follow = o.send("POST", "/api/v1/projects/" + project + "/analysis", Map.of("mode", "FOLLOW_UP"),
                "Idempotency-Key", UUID.randomUUID().toString()).json();
        JsonNode followSession = awaitSession(o, follow.get("sessionId").asString());
        assertThat(followSession.get("status").asString()).isEqualTo("COMPLETED");
        JsonNode followCalls = o.get("/api/v1/agent-sessions/" + followSession.get("id").asString() + "/tool-calls").json();
        assertThat(followCalls.get(0).get("result").asString()).contains("Stripe, but maybe Adyen later");
        assertThat(followCalls.get(1).get("result").asString()).contains("1 question(s), 1 duplicates");
        assertThat(followCalls.get(2).get("result").asString()).as("baseline refused while mandatory questions are open")
                .contains("Not saved").contains("mandatory question");
        JsonNode after = o.get("/api/v1/projects/" + project + "/questionnaire").json();
        JsonNode q3 = after.get(2);
        assertThat(q3.get("parentKey").asString()).isEqualTo("Q-001");
        assertThat(after.get(3).get("duplicateOfKey").asString()).isEqualTo("Q-002");
        assertThat(SIM.sentBodies().getFirst().toString())
                .contains("Review the answers to this project's clarification questions");

        TestHttp out = login(newUser(accounts, Role.USER, false, false));
        assertThat(out.send("POST", "/api/v1/projects/" + project + "/analysis", Map.of("mode", "EXTRACT"),
                "Idempotency-Key", "x").status()).isEqualTo(404);
    }
}
