package com.aisep.requirements;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.requirements.application.ClarificationService.Coverage;
import com.aisep.requirements.application.ClarificationService.NewQuestion;
import com.aisep.requirements.domain.AnalysisLens;
import com.aisep.requirements.domain.GapCategory;
import com.aisep.shared.AisepException;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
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
 * Requirements, clarification, baselines, exports and change requests through the API
 * (FR-REQ-001..003, -021..032, BR-22, BR-23). Analyst submissions are made through the same
 * service the Analyst's tools call.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class RequirementsIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("requirements");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, TestProperties.forDatabase(DATABASE));
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired ProjectDirectory projects;
    @Autowired ClarificationService clarification;
    @Autowired BaselineQuery baselineQuery;
    @Autowired JdbcClient jdbc;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private UUID project(TestHttp owner) {
        UUID id = UUID.fromString(owner.post("/api/v1/projects", Map.of("name", "Req " + UUID.randomUUID().toString()
                .substring(0, 5), "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        lifecycle.transition(id, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "test");
        return id;
    }

    private static List<Coverage> fullCoverage() {
        List<Coverage> c = new ArrayList<>();
        for (GapCategory g : GapCategory.values()) {
            c.add(new Coverage(g.name(), g == GapCategory.DATABASE ? "NOT_APPLICABLE" : "COVERED",
                    g == GapCategory.DATABASE ? "No persistent data in scope" : ""));
        }
        for (AnalysisLens l : AnalysisLens.values()) {
            c.add(new Coverage(l.name(), "COVERED", ""));
        }
        return c;
    }

    private static NewQuestion q(String text, String priority, List<String> reqs, String category, List<String> options) {
        return new NewQuestion(reqs, category, null, text, "Needed to size the system", "Wrong sizing", priority, options, null);
    }

    private JsonNode createRequirement(TestHttp http, UUID project, String type, String text) {
        TestHttp.Response r = http.post("/api/v1/projects/" + project + "/requirements", Map.of("type", type, "text", text,
                "priority", "MUST", "acceptanceCriteria", "Given a visitor, when they register, then an account exists"));
        assertThat(r.status()).as(r.body()).isEqualTo(201);
        return r.json();
    }

    private JsonNode questionnaire(TestHttp http, UUID project) {
        return http.get("/api/v1/projects/" + project + "/questionnaire").json();
    }

    private static JsonNode byKey(JsonNode list, String key) {
        for (JsonNode n : list) {
            if (n.get("key").asString().equals(key)) {
                return n;
            }
        }
        throw new AssertionError(key + " not found in " + list);
    }

    @Test
    @Tag("FR-REQ-001") @Tag("FR-REQ-002") @Tag("FR-REQ-003")
    void requirementsAreVersionedItemsWhoseKeysAreNeverReused() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        UUID project = project(o);
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));

        JsonNode fr1 = createRequirement(o, project, "FUNCTIONAL", "Visitors can register with an e-mail address.");
        JsonNode nfr1 = createRequirement(o, project, "NON_FUNCTIONAL", "Pages load within 2 seconds.");
        assertThat(fr1.get("key").asString()).isEqualTo("FR-001");
        assertThat(nfr1.get("key").asString()).isEqualTo("NFR-001");
        assertThat(fr1.get("version").asInt()).isEqualTo(1);
        String id = fr1.get("id").asString();

        TestHttp.Response edited = o.send("PATCH", "/api/v1/requirements/" + id, Map.of("expectedVersion", 1,
                "text", "Visitors can register with an e-mail address and a password.", "changeNote", "Add password"));
        assertThat(edited.status()).as(edited.body()).isEqualTo(200);
        assertThat(edited.json().get("version").asInt()).isEqualTo(2);
        assertThat(o.send("PATCH", "/api/v1/requirements/" + id, Map.of("expectedVersion", 1, "text", "stale")).status())
                .as("lost update refused").isEqualTo(409);
        JsonNode unchanged = o.send("PATCH", "/api/v1/requirements/" + id, Map.of("expectedVersion", 2,
                "text", "Visitors can register with an e-mail address and a password.")).json();
        assertThat(unchanged.get("version").asInt()).as("no change, no version").isEqualTo(2);
        o.send("PATCH", "/api/v1/requirements/" + id, Map.of("expectedVersion", 2, "status", "WITHDRAWN"));
        JsonNode versions = o.get("/api/v1/requirements/" + id + "/versions").json();
        assertThat(versions.size()).isEqualTo(3);
        assertThat(versions.get(2).get("text").asString()).isEqualTo("Visitors can register with an e-mail address.");
        assertThat(versions.get(1).get("changeNote").asString()).isEqualTo("Add password");
        assertThat(versions.get(0).get("status").asString()).isEqualTo("WITHDRAWN");

        JsonNode fr2 = createRequirement(o, project, "FUNCTIONAL", "Users can reset their password.");
        assertThat(fr2.get("key").asString()).as("the withdrawn key is not reused").isEqualTo("FR-002");
        assertThat(o.post("/api/v1/projects/" + project + "/requirements", Map.of("type", "WISH", "text", "x",
                "priority", "MUST")).status()).isEqualTo(400);
        assertThat(o.post("/api/v1/projects/" + project + "/requirements", Map.of("type", "FUNCTIONAL", "text", "x",
                "priority", "MUST", "sourceRefs", List.of(Map.of("documentId", UUID.randomUUID().toString(), "version", 1))))
                .status()).as("unknown source document").isEqualTo(400);

        TestHttp v = login(viewer);
        assertThat(v.get("/api/v1/projects/" + project + "/requirements").json().size()).isEqualTo(3);
        assertThat(v.send("PATCH", "/api/v1/requirements/" + id, Map.of("expectedVersion", 3, "text", "x")).status())
                .isEqualTo(403);
        TestHttp out = login(newUser(accounts, Role.USER, false, false));
        assertThat(out.get("/api/v1/requirements/" + id).status()).isEqualTo(404);
        assertThatThrownBy(() -> jdbc.sql("UPDATE requirement_versions SET text = 'x'").update())
                .hasRootCauseMessage("ERROR: permission denied for table requirement_versions");
    }

    @Test
    @Tag("FR-REQ-021") @Tag("FR-REQ-022") @Tag("FR-REQ-023") @Tag("FR-REQ-024") @Tag("FR-REQ-025") @Tag("FR-REQ-026")
    @Tag("FR-REQ-027") @Tag("FR-REQ-028") @Tag("FR-REQ-032")
    void questionnairesCoverEveryCategoryAvoidRepeatsAndTakeAnswersAndAssumptions() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        UUID project = project(o);
        createRequirement(o, project, "FUNCTIONAL", "Customers can pay by card.");
        UUID session = UUID.randomUUID();

        List<Coverage> partial = fullCoverage().subList(0, 10);
        assertThatThrownBy(() -> clarification.submitQuestionnaire(owner.id(), project, session, partial, List.of()))
                .isInstanceOfSatisfying(AisepException.class, e -> assertThat(e.code()).isEqualTo("COVERAGE_INCOMPLETE"))
                .hasMessageContaining("BACKUP_RECOVERY").hasMessageContaining("OPERATIONS");
        List<Coverage> lazy = new ArrayList<>(fullCoverage());
        lazy.set(0, new Coverage("MISSING", "NOT_APPLICABLE", ""));
        assertThatThrownBy(() -> clarification.submitQuestionnaire(owner.id(), project, session, lazy, List.of()))
                .as("not applicable needs a reason").isInstanceOf(AisepException.class);

        ClarificationService.Submitted first = clarification.submitQuestionnaire(owner.id(), project, session, fullCoverage(),
                List.of(q("How many concurrent users are expected?", "MANDATORY", List.of("FR-001"), "PERFORMANCE",
                                List.of("Up to 100", "Up to 1 000", "More than 1 000")),
                        q("Which card schemes must be accepted?", "MANDATORY", List.of("FR-001"), "INTEGRATION",
                                List.of("Visa and Mastercard", "All major schemes")),
                        q("Should receipts be e-mailed?", "OPTIONAL", List.of(), "MISSING", List.of("Yes", "No")),
                        q("What is the expected number of concurrent users?", "MANDATORY", List.of(), "PERFORMANCE",
                                List.of())));
        assertThat(first.created()).isEqualTo(3);
        assertThat(first.duplicates()).as("asked twice in one round").isEqualTo(1);
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.CLARIFICATION);
        assertThatThrownBy(() -> clarification.submitQuestionnaire(owner.id(), project, session, fullCoverage(), List.of()))
                .as("one consolidated questionnaire per round").isInstanceOfSatisfying(AisepException.class,
                        e -> assertThat(e.code()).isEqualTo("ROUND_EXISTS"));
        ClarificationService.Submitted second = clarification.submitQuestionnaire(owner.id(), project, UUID.randomUUID(),
                fullCoverage(), List.of(q("Which card schemes should be accepted?", "MANDATORY", List.of(), "INTEGRATION",
                        List.of())));
        assertThat(second.duplicates()).as("asked again in a later round").isEqualTo(1);
        assertThatThrownBy(() -> clarification.submitQuestionnaire(owner.id(), project, UUID.randomUUID(), fullCoverage(),
                List.of(q("x?", "MANDATORY", List.of("FR-999"), "MISSING", List.of())))).isInstanceOf(AisepException.class);

        JsonNode list = questionnaire(o, project);
        JsonNode users = byKey(list, "Q-001");
        assertThat(users.get("reason").asString()).isNotBlank();
        assertThat(users.get("impact").asString()).isEqualTo("Wrong sizing");
        assertThat(users.get("relatedRequirementKeys").get(0).asString()).isEqualTo("FR-001");
        assertThat(users.get("suggestedAnswers").size()).isEqualTo(3);
        assertThat(byKey(list, "Q-004").get("status").asString()).isEqualTo("DUPLICATE");
        assertThat(byKey(list, "Q-004").get("duplicateOfKey").asString()).isEqualTo("Q-001");
        assertThat(byKey(list, "Q-005").get("duplicateOfKey").asString()).isEqualTo("Q-002");

        String base = "/api/v1/questions/";
        String qUsers = users.get("id").asString();
        TestHttp.Response draft = o.put(base + qUsers + "/answer", Map.of("answerText", "Probably about", "finalAnswer", false,
                "asAssumption", false));
        assertThat(draft.status()).as(draft.body()).isEqualTo(200);
        assertThat(draft.json().get("status").asString()).as("partial save keeps it open").isEqualTo("OPEN");
        assertThat(draft.json().get("answer").get("answerText").asString()).isEqualTo("Probably about");
        assertThat(o.put(base + qUsers + "/answer", Map.of("answerText", "", "finalAnswer", true, "asAssumption", false))
                .status()).isEqualTo(400);
        assertThat(o.put(base + qUsers + "/answer", Map.of("answerText", "", "finalAnswer", true, "asAssumption", true))
                .json().get("code").asString()).as("mandatory questions cannot be skipped").isEqualTo("MANDATORY_CANNOT_BE_ASSUMED");
        assertThat(o.put(base + qUsers + "/answer", Map.of("answerText", "", "selectedOptions", List.of("Ten million"),
                "finalAnswer", true, "asAssumption", false)).status()).isEqualTo(400);
        JsonNode answered = o.put(base + qUsers + "/answer", Map.of("answerText", "", "selectedOptions", List.of("Up to 1 000"),
                "finalAnswer", true, "asAssumption", false)).json();
        assertThat(answered.get("status").asString()).isEqualTo("ANSWERED");
        assertThat(o.put(base + byKey(list, "Q-004").get("id").asString() + "/answer", Map.of("answerText", "x",
                "finalAnswer", true, "asAssumption", false)).json().get("code").asString()).isEqualTo("QUESTION_IS_DUPLICATE");

        JsonNode assumed = o.put(base + byKey(list, "Q-003").get("id").asString() + "/answer", Map.of("answerText", "",
                "finalAnswer", true, "asAssumption", true)).json();
        assertThat(assumed.get("status").asString()).isEqualTo("ASSUMED");
        JsonNode assumptions = o.get("/api/v1/projects/" + project + "/registers/ASSUMPTION").json();
        assertThat(assumptions.size()).isEqualTo(1);
        assertThat(assumptions.get(0).get("text").asString()).startsWith("Assumption for Q-003").contains("Yes");

        ClarificationService.Submitted followUps = clarification.submitFollowUps(owner.id(), project, UUID.randomUUID(),
                List.of(new NewQuestion(List.of(), "PERFORMANCE", null, "What peak load happens during sales events?",
                        "Up to 1 000 users may peak", "Under-provisioning", "OPTIONAL", List.of(), "Q-001")));
        assertThat(followUps.created()).isEqualTo(1);
        JsonNode follow = byKey(questionnaire(o, project), "Q-006");
        assertThat(follow.get("parentKey").asString()).isEqualTo("Q-001");
        assertThatThrownBy(() -> clarification.submitFollowUps(owner.id(), project, UUID.randomUUID(),
                List.of(new NewQuestion(List.of(), "PERFORMANCE", null, "Follow-up on an open question?", "r", "i", "OPTIONAL",
                        List.of(), "Q-002")))).as("parent must be answered").isInstanceOf(AisepException.class);
    }

    @Test
    @Tag("FR-REQ-029") @Tag("FR-REQ-030") @Tag("FR-REQ-031") @Tag("FR-REQ-032") @Tag("BR-22") @Tag("BR-23")
    void aBaselineNeedsAnsweredMandatoryQuestionsAndApprovalThenChangesGoThroughChangeRequests() throws Exception {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        UUID project = project(o);
        createRequirement(o, project, "FUNCTIONAL", "Customers can pay by card.");
        createRequirement(o, project, "NON_FUNCTIONAL", "=HYPERLINK(\"http://evil\") payments complete within 3 s.");
        clarification.submitQuestionnaire(owner.id(), project, UUID.randomUUID(), fullCoverage(), List.of(
                q("Which card schemes must be accepted?", "MANDATORY", List.of(), "INTEGRATION", List.of("Visa", "All")),
                q("Should receipts be e-mailed?", "OPTIONAL", List.of(), "MISSING", List.of("Yes", "No"))));
        o.post("/api/v1/projects/" + project + "/registers", Map.of("register", "RISK", "text", "Card provider outage",
                "attributes", Map.of("likelihood", "LOW")));

        TestHttp.Response blocked = o.post("/api/v1/projects/" + project + "/baseline-draft", Map.of("summary", "First"));
        assertThat(blocked.status()).isEqualTo(422);
        assertThat(blocked.json().get("code").asString()).isEqualTo("MANDATORY_QUESTIONS_OPEN");
        JsonNode list = questionnaire(o, project);
        o.put("/api/v1/questions/" + byKey(list, "Q-001").get("id").asString() + "/answer", Map.of("answerText", "",
                "selectedOptions", List.of("Visa"), "finalAnswer", true, "asAssumption", false));
        o.put("/api/v1/questions/" + byKey(list, "Q-002").get("id").asString() + "/answer", Map.of("answerText", "",
                "finalAnswer", true, "asAssumption", true));

        JsonNode draft = o.post("/api/v1/projects/" + project + "/baseline-draft", Map.of("summary", "First baseline")).json();
        assertThat(draft.get("status").asString()).isEqualTo("PENDING_APPROVAL");
        assertThat(draft.get("items").asInt()).isEqualTo(2);
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.BASELINE_PENDING);
        assertThat(o.post("/api/v1/projects/" + project + "/baseline-draft", Map.of()).status()).isIn(409, 422);

        // An edit while the draft waits withdraws it; the stale approval request cannot be approved.
        String fr1 = o.get("/api/v1/projects/" + project + "/requirements").json().get(0).get("id").asString();
        String staleApproval = draft.get("approvalId").asString();
        o.send("PATCH", "/api/v1/requirements/" + fr1, Map.of("expectedVersion", 1, "priority", "SHOULD"));
        assertThat(projects.find(project).orElseThrow().state()).isEqualTo(ProjectState.CLARIFICATION);
        assertThat(o.get("/api/v1/projects/" + project + "/baselines").json().get(0).get("status").asString())
                .isEqualTo("SUPERSEDED");
        assertThat(o.post("/api/v1/approvals/" + staleApproval + "/decision", Map.of("decision", "APPROVED")).status())
                .as("nothing left to approve in clarification").isEqualTo(403);

        JsonNode second = o.post("/api/v1/projects/" + project + "/baseline-draft", Map.of("summary", "Second")).json();
        TestHttp.Response decided = o.post("/api/v1/approvals/" + second.get("approvalId").asString() + "/decision",
                Map.of("decision", "APPROVED", "comment", "Agreed"));
        assertThat(decided.status()).as(decided.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10)).until(() -> projects.find(project).orElseThrow().state() == ProjectState.BASELINED);
        JsonNode baselines = o.get("/api/v1/projects/" + project + "/baselines").json();
        assertThat(baselines.get(0).get("status").asString()).isEqualTo("APPROVED");
        String baselineId = baselines.get(0).get("id").asString();
        assertThat(baselineQuery.approved(project).orElseThrow().requirements()).hasSize(2);

        JsonNode detail = o.get("/api/v1/baselines/" + baselineId).json();
        assertThat(detail.get("requirements").size()).isEqualTo(2);
        assertThat(detail.get("registers").toString()).contains("ASSUMPTION").contains("Card provider outage");
        String md = o.get("/api/v1/baselines/" + baselineId + "/export?format=md").body();
        assertThat(md).contains("# Requirement baseline 2").contains("## Assumptions (not confirmed requirements)")
                .contains("FR-001").contains("## Traceability matrix (skeleton)").contains("Card provider outage");
        String csv = o.get("/api/v1/baselines/" + baselineId + "/export?format=csv").body();
        assertThat(csv).contains("\"'=HYPERLINK(").contains("ASSUMPTION (not a confirmed requirement)");
        byte[] xlsx = o.download("/api/v1/baselines/" + baselineId + "/export?format=xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheet("Requirements").getPhysicalNumberOfRows()).isEqualTo(3);
            assertThat(wb.getSheet("RTM").getRow(1).getCell(0).getStringCellValue()).isEqualTo("FR-001");
            assertThat(wb.getSheet("Requirements").getRow(2).getCell(4).getStringCellValue()).startsWith("'=HYPERLINK");
            assertThat(wb.getSheet("Registers").getRow(1).getCell(0).getStringCellValue()).startsWith("ASSUMPTION");
        }
        assertThat(o.get("/api/v1/baselines/" + baselineId + "/export?format=pdf").status()).isEqualTo(400);
        assertThat(new String(xlsx, 0, 2, StandardCharsets.ISO_8859_1)).isEqualTo("PK");

        // After baseline, requirements change only through change requests (BR-23).
        assertThat(o.send("PATCH", "/api/v1/requirements/" + fr1, Map.of("expectedVersion", 2, "text", "x")).status())
                .isEqualTo(403);
        assertThat(o.post("/api/v1/projects/" + project + "/requirements", Map.of("type", "FUNCTIONAL", "text", "x",
                "priority", "MUST")).status()).isEqualTo(403);
        assertThat(o.post("/api/v1/projects/" + project + "/change-requests", Map.of("title", "Bad", "changes",
                List.of(Map.of("action", "MODIFY", "reqKey", "FR-404")))).status()).isEqualTo(400);
        TestHttp.Response cr = o.post("/api/v1/projects/" + project + "/change-requests", Map.of("title", "Add wallets",
                "description", "Customers asked for wallets", "changes", List.of(
                        Map.of("action", "ADD", "type", "FUNCTIONAL", "text", "Customers can pay with a mobile wallet.",
                                "priority", "SHOULD"),
                        Map.of("action", "MODIFY", "reqKey", "FR-001", "text", "Customers can pay by card or wallet."),
                        Map.of("action", "WITHDRAW", "reqKey", "NFR-001"))));
        assertThat(cr.status()).as(cr.body()).isEqualTo(201);
        assertThat(cr.json().get("crKey").asString()).isEqualTo("CR-001");
        assertThat(cr.json().get("status").asString()).isEqualTo("PENDING_APPROVAL");
        o.post("/api/v1/approvals/" + cr.json().get("approvalId").asString() + "/decision", Map.of("decision", "APPROVED"));
        await().atMost(Duration.ofSeconds(10)).until(() -> baselineQuery.approved(project).orElseThrow().baselineNo() == 3);
        BaselineQuery.ApprovedBaseline third = baselineQuery.approved(project).orElseThrow();
        assertThat(third.requirements()).extracting(BaselineQuery.BaselineRequirement::key).containsExactly("FR-001", "FR-002");
        assertThat(third.requirements().getFirst().text()).isEqualTo("Customers can pay by card or wallet.");
        JsonNode all = o.get("/api/v1/projects/" + project + "/baselines").json();
        assertThat(all.get(0).get("status").asString()).isEqualTo("APPROVED");
        assertThat(all.get(1).get("status").asString()).as("previous baseline superseded, kept").isEqualTo("SUPERSEDED");
        assertThat(o.get("/api/v1/baselines/" + baselineId).json().get("requirements").get(0).get("text").asString())
                .as("an approved baseline never changes").isEqualTo("Customers can pay by card.");
        assertThat(o.get("/api/v1/projects/" + project + "/change-requests").json().get(0).get("status").asString())
                .isEqualTo("APPROVED");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE project_id = :p AND event_type IN ('BASELINE_APPROVED',"
                + "'CHANGE_REQUEST_APPLIED','BASELINE_DRAFT_WITHDRAWN')").param("p", project).query(Long.class).single())
                .isEqualTo(3);

        TestHttp out = login(newUser(accounts, Role.USER, false, false));
        assertThat(out.get("/api/v1/baselines/" + baselineId + "/export?format=md").status()).isEqualTo(404);
    }

    @Test
    @Tag("FR-REQ-031")
    void aRejectedBaselineReturnsTheProjectToClarification() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        UUID project = project(o);
        createRequirement(o, project, "FUNCTIONAL", "Customers can pay by card.");
        JsonNode draft = o.post("/api/v1/projects/" + project + "/baseline-draft", Map.of("summary", "Try")).json();
        o.post("/api/v1/approvals/" + draft.get("approvalId").asString() + "/decision", Map.of("decision", "CHANGES_REQUESTED",
                "comment", "Add security requirements"));
        await().atMost(Duration.ofSeconds(10)).until(() -> projects.find(project).orElseThrow().state()
                == ProjectState.CLARIFICATION);
        assertThat(o.get("/api/v1/projects/" + project + "/baselines").json().get(0).get("status").asString())
                .isEqualTo("REJECTED");
    }
}
