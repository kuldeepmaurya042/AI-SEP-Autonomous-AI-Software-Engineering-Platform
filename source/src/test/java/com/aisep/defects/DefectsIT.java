package com.aisep.defects;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.defects.application.DefectService;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.orchestration.OrchestrationFixture;
import com.aisep.orchestration.application.ExecutionEngine;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.scm.ZipFixtures;
import com.aisep.scm.api.SourceStatus;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Defects (FR-DEF-001..007, FR-TST-009, BR-31): raised from a failed execution with links, the
 * lifecycle enforced per role and acting mode, FIXED → RETEST taken by the platform when a
 * successful build contains the fix commit, closure only with a newer passing re-execution by a
 * Tester, Owner approval for deferral and risk acceptance, and the export.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class DefectsIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("defects");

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
    @Autowired DefectService defects;
    @Autowired SourceStatus source;
    @Autowired ExecutionEngine engine;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    private ToolProvider provider(String tool) {
        return providers.stream().filter(p -> p.tools().stream().anyMatch(t -> t.key().equals(tool))).findFirst().orElseThrow();
    }

    private ToolProvider.Result call(UUID project, UUID user, String role, String tool, Map<String, ?> input) {
        return provider(tool).execute(new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), project, user, role, tool,
                json.writeValueAsString(input)));
    }

    private static Map<String, Object> manualCase(String title, String req) {
        Map<String, Object> m = new HashMap<>();
        m.put("title", title);
        m.put("requirementKeys", List.of(req));
        m.put("category", "NEGATIVE");
        m.put("objective", "Check " + title.toLowerCase());
        m.put("steps", List.of("Open the sign-in page", "Enter a wrong password"));
        m.put("expected", "Sign-in is refused");
        m.put("executionMode", "MANUAL");
        return m;
    }

    private UUID buildRun(UUID project, String commit, int exitCode) {
        UUID image = jdbc.sql("SELECT id FROM sandbox_images WHERE name = 'defects-it'").query(UUID.class).optional()
                .orElseGet(() -> {
                    UUID id = UUID.randomUUID();
                    jdbc.sql("""
                            INSERT INTO sandbox_images (id, name, reference, digest, purpose, registered_at)
                            VALUES (:id, 'defects-it', 'example/build:1', :d, 'BUILD', now())""").param("id", id)
                            .param("d", "sha256:" + "a".repeat(64)).update();
                    return id;
                });
        UUID run = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO sandbox_runs (id, project_id, kind, image_id, commands, source_access, network, status, outcome,
                    exit_code, started_at, finished_at, created_at, commit_sha, purpose)
                VALUES (:id, :p, 'BUILD', :img, '["bash build.sh"]', 'READ_ONLY', 'NONE', 'FINISHED', 'EXITED', :exit, now(),
                    now(), now(), :sha, 'DEVELOPER')""").param("id", run).param("p", project).param("img", image)
                .param("exit", exitCode).param("sha", commit).update();
        return run;
    }

    @Test
    @Tag("FR-DEF-001") @Tag("FR-DEF-002") @Tag("FR-DEF-003") @Tag("FR-DEF-004") @Tag("FR-DEF-005") @Tag("FR-DEF-006")
    @Tag("FR-DEF-007") @Tag("FR-TST-009") @Tag("BR-31") @Tag("FR-AGT-007")
    void defectsFollowTheLifecycle() throws Exception {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary tester = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), tester.id(), Capability.TESTER, null);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        OrchestrationFixture fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("DEVELOPMENT", "TESTING"), 3,
                new ZipFixtures().file("README.md", "# Shop\n").bytes(), List.of(
                        new String[] {"FUNCTIONAL", "Customers can sign in."},
                        new String[] {"FUNCTIONAL", "Customers can search the catalogue."}), List.of("bash test.sh"));
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "t");
        for (UserSummary u : List.of(tester, dev)) {
            assertThat(o.post("/api/v1/projects/" + project + "/members", Map.of("userId", u.id().toString(), "role",
                    "CONTRIBUTOR")).status()).isIn(200, 201);
        }
        assertThat(o.post("/api/v1/projects/" + project + "/members", Map.of("userId", viewer.id().toString(), "role",
                "VIEWER")).status()).isIn(200, 201);
        TestHttp t = fx.login(tester);
        TestHttp d = fx.login(dev);
        TestHttp v = fx.login(viewer);
        String base = "/api/v1/projects/" + project;

        // A failed manual execution of TC-0001 (FR-001).
        assertThat(t.post(base + "/test-cases", manualCase("Wrong password is refused", "FR-001")).status()).isEqualTo(201);
        assertThat(t.post(base + "/test-cases", manualCase("Search is refused for blank text", "FR-002")).status()).isEqualTo(201);
        JsonNode cases = t.get(base + "/test-cases").json();
        String tc1 = cases.get(0).get("id").asString();
        String tc2 = cases.get(1).get("id").asString();
        String oldPass = t.post("/api/v1/test-cases/" + tc1 + "/executions", Map.of("status", "PASS", "actual", "Refused"))
                .json().get("id").asString();
        String failed = t.post("/api/v1/test-cases/" + tc1 + "/executions", Map.of("status", "FAIL", "actual",
                "Signed in with the wrong password", "environment", "Firefox 140")).json().get("id").asString();

        // Raised from the failed execution: pre-filled and linked (FR-TST-009, FR-DEF-003). Only testers raise.
        assertThat(d.post(base + "/defects", Map.of("severity", "HIGH", "title", "x")).status()).isEqualTo(403);
        assertThat(t.post(base + "/defects", Map.of("severity", "HIGH", "executionId", oldPass)).status())
                .as("a passing execution raises nothing").isEqualTo(400);
        JsonNode def1 = t.post(base + "/defects", Map.of("severity", "HIGH", "executionId", failed)).json();
        assertThat(def1.get("defectKey").asString()).isEqualTo("DEF-0001");
        assertThat(def1.get("status").asString()).isEqualTo("NEW");
        assertThat(def1.get("source").asString()).isEqualTo("TEST_EXECUTION");
        assertThat(def1.get("title").asString()).isEqualTo("TC-0001 fails: Wrong password is refused");
        assertThat(def1.get("stepsToReproduce").asString()).isEqualTo("1. Open the sign-in page\n2. Enter a wrong password");
        assertThat(def1.get("expected").asString()).isEqualTo("Sign-in is refused");
        assertThat(def1.get("actual").asString()).isEqualTo("Signed in with the wrong password");

        // NFR-REL-04: an edit names the version it changes; a stale edit is refused, not silently lost.
        String def1Id = def1.get("id").asString();
        TestHttp.Response read = t.get("/api/v1/defects/" + def1Id);
        String etag = read.header("ETag");
        assertThat(etag).isEqualTo("\"" + def1.get("version").asInt() + "\"");
        assertThat(t.send("PATCH", "/api/v1/defects/" + def1Id, Map.of("environment", "Firefox 141")).status())
                .as("If-Match required").isEqualTo(428);
        TestHttp.Response first = t.send("PATCH", "/api/v1/defects/" + def1Id, Map.of("environment", "Firefox 141"), "If-Match", etag);
        assertThat(first.status()).as(first.body()).isEqualTo(200);
        assertThat(first.header("ETag")).isNotEqualTo(etag);
        TestHttp.Response stale = t.send("PATCH", "/api/v1/defects/" + def1Id, Map.of("environment", "Chrome 150"), "If-Match", etag);
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.json().get("code").asString()).isEqualTo("STALE_VERSION");
        assertThat(t.get("/api/v1/defects/" + def1Id).json().get("defect").get("environment").asString()).isEqualTo("Firefox 141");
        assertThat(def1.get("environment").asString()).isEqualTo("Firefox 140");
        String id1 = def1.get("id").asString();
        JsonNode detail = t.get("/api/v1/defects/" + id1).json();
        assertThat(detail.get("links").findValuesAsString("linkType")).containsExactlyInAnyOrder("REQUIREMENT", "TEST_CASE",
                "EXECUTION");
        assertThat(detail.get("history")).hasSize(1);
        assertThat(v.get("/api/v1/defects/" + id1).status()).as("viewers read").isEqualTo(200);
        assertThat(v.post("/api/v1/defects/" + id1 + "/transitions", Map.of("to", "REJECTED", "comment", "no")).status())
                .isEqualTo(403);
        assertThat(t.post(base + "/defects", Map.of("severity", "SEVERE", "title", "x")).status()).isEqualTo(400);
        assertThat(t.post(base + "/defects", Map.of("severity", "LOW", "title", "x", "requirementKeys", List.of("FR-099")))
                .status()).isEqualTo(400);

        // The Developer agent does not raise defects (BR-31).
        ToolProvider.Result r = call(project, dev.id(), "DEVELOPER", "create_defect", Map.of("severity", "LOW", "title", "x"));
        assertThat(r.error()).isTrue();
        assertThat(r.content()).contains("does not raise defects");

        // Triage: only a holder of DEVELOPER can be assigned.
        String tr = "/api/v1/defects/" + id1 + "/transitions";
        assertThat(t.post(tr, Map.of("to", "ASSIGNED", "assigneeId", viewer.id().toString())).status()).isEqualTo(400);
        assertThat(t.post(tr, Map.of("to", "ASSIGNED")).status()).isEqualTo(400);
        assertThat(d.post(tr, Map.of("to", "ASSIGNED", "assigneeId", dev.id().toString())).status())
                .as("the developer does not triage").isEqualTo(403);
        assertThat(t.post(tr, Map.of("to", "ASSIGNED", "assigneeId", dev.id().toString())).json().get("status").asString())
                .isEqualTo("ASSIGNED");
        assertThat(t.post(tr, Map.of("to", "CLOSED")).status()).isEqualTo(422);

        // The Developer agent: ASSIGNED → IN_PROGRESS → FIXED, never further (BR-31).
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "REJECTED", "comment", "no"));
        assertThat(r.error()).isTrue();
        assertThat(r.content()).contains("allowed: [IN_PROGRESS]");
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "IN_PROGRESS"));
        assertThat(r.error()).as(r.content()).isFalse();
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "FIXED"));
        assertThat(r.content()).contains("Give the fix commit");
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "FIXED", "fixCommit",
                "0123456789abcdef"));
        assertThat(r.content()).contains("is not in the project's repository");
        String oldHead = source.headSha(project).orElseThrow();
        ToolProvider.Result written = call(project, dev.id(), "DEVELOPER", "write_file", Map.of("path", "login.sh", "content",
                "echo refuse\n"));
        assertThat(written.error()).as(written.content()).isFalse();
        ToolProvider.Result commit = call(project, dev.id(), "DEVELOPER", "commit_changes", Map.of("message",
                "Refuse wrong passwords", "branch", "aisep/def-0001"));
        Matcher m = Pattern.compile("Committed ([0-9a-f]{40})").matcher(commit.content());
        assertThat(m.find()).as(commit.content()).isTrue();
        String fix = m.group(1);
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "FIXED", "fixCommit",
                fix.substring(0, 10)));
        assertThat(r.content()).as("no build contains the fix yet").contains("is now FIXED");
        JsonNode fixed = t.get("/api/v1/defects/" + id1).json().get("defect");
        assertThat(fixed.get("fixCommit").asString()).isEqualTo(fix);
        assertThat(fixed.get("fixedAt").isNull()).isFalse();
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "CLOSED"));
        assertThat(r.error()).isTrue();
        assertThat(d.post(tr, Map.of("to", "RETEST")).status()).as("RETEST is the platform's").isEqualTo(422);

        // FIXED → RETEST only when a successful build contains the fix (SDD 11.2).
        assertThat(defects.runFinished(buildRun(project, oldHead, 0))).as("the old head lacks the fix").isNull();
        assertThat(defects.runFinished(buildRun(project, fix, 1))).as("a failed build").isNull();
        assertThat(defects.runFinished(buildRun(project, fix + "+changes", 0))).contains("DEF-0001");
        detail = t.get("/api/v1/defects/" + id1).json();
        assertThat(detail.get("defect").get("status").asString()).isEqualTo("RETEST");
        JsonNode systemStep = detail.get("history").get(detail.get("history").size() - 1);
        assertThat(systemStep.get("actorKind").asString()).isEqualTo("SYSTEM");
        assertThat(systemStep.get("evidence").get("fixCommit").asString()).isEqualTo(fix);

        // RETEST → CLOSED only with a passing re-execution after the fix, on a linked case, by a Tester.
        r = call(project, dev.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0001", "to", "CLOSED", "executionId",
                oldPass));
        assertThat(r.content()).contains("BR-31");
        assertThat(t.post(tr, Map.of("to", "CLOSED")).status()).isEqualTo(400);
        assertThat(t.post(tr, Map.of("to", "CLOSED", "executionId", failed)).json().get("code").asString())
                .isEqualTo("WRONG_RESULT");
        assertThat(t.post(tr, Map.of("to", "CLOSED", "executionId", oldPass)).json().get("code").asString())
                .isEqualTo("RETEST_TOO_OLD");
        String otherCase = t.post("/api/v1/test-cases/" + tc2 + "/executions", Map.of("status", "PASS", "actual", "ok")).json()
                .get("id").asString();
        assertThat(t.post(tr, Map.of("to", "CLOSED", "executionId", otherCase)).json().get("code").asString())
                .isEqualTo("CASE_NOT_LINKED");
        String retest = t.post("/api/v1/test-cases/" + tc1 + "/executions", Map.of("status", "PASS", "actual", "Refused")).json()
                .get("id").asString();
        assertThat(d.post(tr, Map.of("to", "CLOSED", "executionId", retest)).status()).as("the developer cannot close")
                .isEqualTo(403);
        assertThat(o.post(tr, Map.of("to", "CLOSED", "executionId", retest)).status()).as("nor the Owner without TESTER")
                .isEqualTo(403);
        JsonNode candidates = t.get("/api/v1/defects/" + id1).json().get("retestCandidates");
        assertThat(candidates.findValuesAsString("id")).as("only re-executions of linked cases after the fix")
                .containsExactly(retest);
        assertThat(t.post(tr, Map.of("to", "CLOSED", "executionId", retest)).json().get("status").asString()).isEqualTo("CLOSED");

        // Reopened with a reason; the fix is cleared. FIXED again with a build that already contains it → RETEST at once.
        assertThat(t.post(tr, Map.of("to", "REOPENED")).status()).isEqualTo(400);
        assertThat(t.post(tr, Map.of("to", "REOPENED", "comment", "Seen again in production-like data")).json().get("status")
                .asString()).isEqualTo("REOPENED");
        assertThat(t.get("/api/v1/defects/" + id1).json().get("defect").get("fixCommit").isNull()).isTrue();
        t.post(tr, Map.of("to", "ASSIGNED", "assigneeId", dev.id().toString()));
        d.post(tr, Map.of("to", "IN_PROGRESS"));
        assertThat(d.post(tr, Map.of("to", "FIXED", "fixCommit", fix)).json().get("status").asString()).isEqualTo("RETEST");

        // Deferral and risk acceptance: a Tester's request waits for the Owner (FR-DEF-005).
        String id2 = t.post(base + "/defects", Map.of("severity", "LOW", "title", "Typo on the search page", "requirementKeys",
                List.of("FR-002"))).json().get("id").asString();
        String tr2 = "/api/v1/defects/" + id2 + "/transitions";
        assertThat(t.post(tr2, Map.of("to", "DEFERRED")).status()).as("justification needed").isEqualTo(400);
        JsonNode pending = t.post(tr2, Map.of("to", "DEFERRED", "comment", "Cosmetic; next release")).json();
        assertThat(pending.get("pendingOwner").asBoolean()).isTrue();
        assertThat(pending.get("status").asString()).isEqualTo("NEW");
        assertThat(t.post(tr2, Map.of("to", "ACCEPTED_RISK", "comment", "x")).status()).isEqualTo(409);
        r = call(project, tester.id(), "TESTER", "update_defect", Map.of("key", "DEF-0002", "to", "DEFERRED", "comment", "x"));
        assertThat(r.content()).contains("already has a request");
        assertThat(t.post("/api/v1/defects/" + id2 + "/owner-request/decision", Map.of("approve", true)).status())
                .isEqualTo(403);
        JsonNode available = t.get("/api/v1/defects/" + id2).json().get("available");
        assertThat(available.findValuesAsString("to")).doesNotContain("DEFERRED");
        assertThat(o.post("/api/v1/defects/" + id2 + "/owner-request/decision", Map.of("approve", true, "comment", "Agreed"))
                .json().get("status").asString()).isEqualTo("DEFERRED");
        JsonNode reqs = o.get("/api/v1/defects/" + id2).json().get("requests");
        assertThat(reqs.get(0).get("status").asString()).isEqualTo("APPROVED");

        String id3 = t.post(base + "/defects", Map.of("severity", "MEDIUM", "title", "Slow search")).json().get("id").asString();
        String tr3 = "/api/v1/defects/" + id3 + "/transitions";
        t.post(tr3, Map.of("to", "ACCEPTED_RISK", "comment", "Only with huge catalogues"));
        assertThat(o.post("/api/v1/defects/" + id3 + "/owner-request/decision", Map.of("approve", false)).status())
                .as("a rejection needs a reason").isEqualTo(400);
        assertThat(o.post("/api/v1/defects/" + id3 + "/owner-request/decision", Map.of("approve", false, "comment",
                "Fix it")).json().get("status").asString()).isEqualTo("NEW");
        // Agents never take Owner decisions, even for a user who is the Owner.
        r = call(project, owner.id(), "DEVELOPER", "update_defect", Map.of("key", "DEF-0003", "to", "ACCEPTED_RISK", "comment",
                "x"));
        assertThat(r.error()).isTrue();
        assertThat(o.post(tr3, Map.of("to", "ACCEPTED_RISK", "comment", "Accepted for release 1")).json().get("status")
                .asString()).isEqualTo("ACCEPTED_RISK");
        assertThat(o.post(tr3, Map.of("to", "REOPENED", "comment", "Customers complain")).json().get("status").asString())
                .isEqualTo("REOPENED");

        // Links are validated, release links against the project's releases (M16).
        String links = "/api/v1/defects/" + id2 + "/links";
        assertThat(t.post(links, Map.of("type", "FINDING", "target", "SF-001")).json().get("code").asString())
                .isEqualTo("UNKNOWN_FINDING");
        TestHttp.Response noRelease = t.post(links, Map.of("type", "RELEASE", "target", "R1"));
        assertThat(noRelease.status()).isEqualTo(400);
        assertThat(noRelease.json().get("code").asString()).isEqualTo("UNKNOWN_RELEASE");
        assertThat(t.post(links, Map.of("type", "COMMIT", "target", "deadbeefdead")).status()).isEqualTo(400);
        assertThat(t.post(links, Map.of("type", "TEST_CASE", "target", "TC-0099")).status()).isEqualTo(400);
        assertThat(t.post(links, Map.of("type", "TEST_CASE", "target", "TC-0002")).status()).isEqualTo(201);
        assertThat(t.post(links, Map.of("type", "COMMIT", "target", fix.substring(0, 8))).json().findValuesAsString("target"))
                .contains(fix);
        assertThat(v.post(links, Map.of("type", "TEST_CASE", "target", "TC-0001")).status()).isEqualTo(403);

        // read_defects for agents.
        r = call(project, dev.id(), "DEVELOPER", "read_defects", Map.of("part", "list", "assignedToMe", true));
        assertThat(r.untrusted()).isTrue();
        assertThat(r.content()).contains("DEF-0001 [HIGH, RETEST]").doesNotContain("DEF-0002");
        r = call(project, tester.id(), "TESTER", "read_defects", Map.of("part", "defect", "key", "def-0001"));
        assertThat(r.content()).contains("FIXED → RETEST by SYSTEM").contains("IN_PROGRESS → FIXED by AGENT DEVELOPER");

        // Filters and export (FR-DEF-007); formula cells are neutralised.
        TestHttp.Response formula = t.post(base + "/defects", Map.of("severity", "INFORMATIONAL", "title", "=HYPERLINK(\"http://x\")"));
        assertThat(formula.status()).as(formula.body()).isEqualTo(201);
        assertThat(t.get(base + "/defects?status=NEW").json().findValuesAsString("defectKey")).containsExactly("DEF-0004");
        assertThat(t.get(base + "/defects?severity=HIGH").json()).hasSize(1);
        assertThat(t.get(base + "/defects?q=typo").json().findValuesAsString("defectKey")).containsExactly("DEF-0002");
        String csv = new String(v.download(base + "/defects/export?format=csv"), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\"Key\",\"Title\",\"Severity\"").contains("\"DEF-0001\"").contains("\"'=HYPERLINK(")
                .contains(fix).contains(dev.username());
        byte[] xlsx = v.download(base + "/defects/export?format=xlsx&severity=HIGH");
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheet("Defects").getLastRowNum()).isEqualTo(1);
            assertThat(wb.getSheet("Defects").getRow(1).getCell(0).getStringCellValue()).isEqualTo("DEF-0001");
        }
        assertThat(v.get(base + "/defects/export?format=pdf").status()).isEqualTo(400);

        // Open defects appear in the delivery summary.
        assertThat(json.writeValueAsString(engine.deliverySummary(project).get("openDefects"))).contains("DEF-0001")
                .contains("DEF-0003").doesNotContain("DEF-0002");

        // A failing re-execution after the fix reopens it and clears the fix (RETEST → REOPENED).
        String failingRetest = t.post("/api/v1/test-cases/" + tc1 + "/executions", Map.of("status", "FAIL", "actual",
                "Still signs in")).json().get("id").asString();
        assertThat(t.post(tr, Map.of("to", "REOPENED", "executionId", retest)).json().get("code").asString())
                .isEqualTo("WRONG_RESULT");
        assertThat(t.post(tr, Map.of("to", "REOPENED", "executionId", failingRetest)).json().get("status").asString())
                .isEqualTo("REOPENED");
        assertThat(t.get("/api/v1/defects/" + id1).json().get("defect").get("fixCommit").isNull()).isTrue();

        // History is append-only for the application.
        assertThat(jdbc.sql("SELECT count(*) FROM issue_transitions WHERE issue_id = :d").param("d", UUID.fromString(id1))
                .query(Long.class).single()).isGreaterThanOrEqualTo(10);
        assertThatThrownBy(() -> jdbc.sql("UPDATE defects SET status = 'FIXED' WHERE id = :d")
                .param("d", UUID.fromString(id1)).update())
                .hasMessageContaining("ck_defects_fixed");
    }
}
