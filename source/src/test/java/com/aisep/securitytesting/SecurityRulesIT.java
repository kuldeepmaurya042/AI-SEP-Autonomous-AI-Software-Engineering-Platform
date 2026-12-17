package com.aisep.securitytesting;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.defects.domain.Severity;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.orchestration.OrchestrationFixture;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.securitytesting.application.FindingService;
import com.aisep.securitytesting.domain.NormalizedFinding;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security testing rules without the sandbox (FR-SCN-001, -005..008): scope validation, threat
 * models, the Security Tester tools, confirmation evidence, Owner decisions and manual verification.
 * The one tool finding used for verification is recorded through the same path as a scan report
 * (the live scans are in {@link SecurityIT}).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class SecurityRulesIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("securityrules");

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
    @Autowired FindingService findings;
    @Autowired JdbcSecurityStore store;
    @Autowired JsonMapper json;

    private ToolProvider.Result call(UUID project, UUID user, String role, String tool, Object input) {
        ToolProvider p = providers.stream().filter(x -> x.tools().stream().anyMatch(t -> t.key().equals(tool))).findFirst()
                .orElseThrow();
        return p.execute(new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), project, user, role, tool,
                input instanceof String s ? s : json.writeValueAsString(input)));
    }

    @Test
    @Tag("FR-SCN-001") @Tag("FR-SCN-005") @Tag("FR-SCN-006") @Tag("FR-SCN-007") @Tag("FR-SCN-008")
    void rulesWithoutTheSandbox() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary st = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        capabilities.grant(admin.id(), st.id(), Capability.SECURITY_TESTER, null);
        capabilities.grant(admin.id(), owner.id(), Capability.TESTER, null);
        capabilities.grant(admin.id(), owner.id(), Capability.DEVELOPER, null);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        OrchestrationFixture fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("DEVELOPMENT", "TESTING"), 3);
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "t");
        for (UserSummary u : List.of(st, dev)) {
            o.post("/api/v1/projects/" + project + "/members", Map.of("userId", u.id().toString(), "role", "CONTRIBUTOR"));
        }
        TestHttp s = fx.login(st);
        String base = "/api/v1/projects/" + project;
        Instant now = Instant.now();

        // Scope validation lists every problem at once.
        Map<String, Object> bad = new HashMap<>();
        bad.put("targets", List.of(Map.of("type", "IMAGE", "ref", "not-registered"), Map.of("type", "PLANET", "ref", "x"),
                Map.of("type", "TEST_ENVIRONMENT", "ref", "env/missing.yaml"), Map.of("type", "SOURCE", "ref", ""),
                Map.of("type", "SOURCE", "ref", "")));
        bad.put("tools", List.of("NMAP", "SONARQUBE", "TRIVY_IMAGE"));
        bad.put("windowStart", now.minus(200, ChronoUnit.DAYS).toString());
        bad.put("windowEnd", now.minus(1, ChronoUnit.DAYS).toString());
        bad.put("authorizationStatement", "ok");
        TestHttp.Response badScope = s.post(base + "/security/scopes", bad);
        assertThat(badScope.status()).as(badScope.body()).isEqualTo(400);
        String problems = badScope.json().get("detail").asString();
        assertThat(problems).contains("already ended").contains("at most 90 days").contains("20 to 5000")
                .contains("'NMAP' is not a tool").contains("not an active registered image").contains("not a target type")
                .contains("not in the test assets").contains("listed twice").contains("SONARQUBE needs a SonarQube server")
                .contains("TRIVY_IMAGE needs a target of type");
        Map<String, Object> scope = Map.of("targets", List.of(Map.of("type", "SOURCE", "ref", "")), "tools", List.of("TRIVY_SECRET"),
                "windowStart", now.plus(1, ChronoUnit.DAYS).toString(), "windowEnd", now.plus(2, ChronoUnit.DAYS).toString(),
                "authorizationStatement", "Authorized by the Owner for a later window.");
        String future = s.post(base + "/security/scopes", scope).json().get("id").asString();
        assertThat(s.post("/api/v1/security/scopes/" + future + "/confirm", Map.of()).json().get("active").asBoolean()).isFalse();
        assertThat(s.post("/api/v1/security/scopes/" + future + "/confirm", Map.of()).status()).isEqualTo(409);
        assertThat(s.send("POST", base + "/security/scans", Map.of("tool", "TRIVY_SECRET")).json().get("code").asString())
                .isEqualTo("OUTSIDE_WINDOW");
        assertThat(s.send("POST", base + "/security/scans", Map.of("tool", "WHATEVER")).status()).isEqualTo(400);
        assertThat(s.get(base + "/security/scopes").json()).hasSize(1);

        // Threat models: by tool and REST, validated against the baseline, versioned.
        assertThat(s.get(base + "/security/threat-model").status()).isEqualTo(204);
        ToolProvider.Result invalid = call(project, st.id(), "SECURITY_TESTER", "submit_threat_model", Map.of("components",
                List.of(Map.of("name", "API", "threats", List.of(Map.of("category", "PHISHING", "threat", "x", "status", "OPEN"))))));
        assertThat(invalid.content()).contains("not a STRIDE category");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "submit_threat_model", Map.of("changeNote", "First cut", "components",
                List.of(Map.of("name", "API", "threats", List.of(Map.of("category", "SPOOFING", "threat", "Stolen session",
                        "mitigation", "Short sessions", "status", "MITIGATED", "requirementKeys", List.of("FR-001")))))))
                .content()).contains("v1 saved");
        assertThat(s.post(base + "/security/threat-model", Map.of("components", List.of(Map.of("name", "Database", "threats",
                List.of(Map.of("category", "TAMPERING", "threat", "Direct writes", "status", "PLANNED")))))).json().get("version")
                .asInt()).isEqualTo(2);
        assertThat(s.get(base + "/security/threat-model").json().get("version").asInt()).isEqualTo(2);
        assertThat(o.post(base + "/security/threat-model", Map.of("components", List.of())).status()).isEqualTo(403);
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", Map.of("part", "threat_model")).content())
                .contains("v2");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", Map.of("part", "scope")).content())
                .contains("TRIVY_SECRET");
        assertThat(call(project, st.id(), "TESTER", "submit_threat_model", Map.of()).content()).contains("Only the Security Tester");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", Map.of("part", "nonsense")).error()).isTrue();
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", "not json").error()).isTrue();
        assertThat(call(project, st.id(), "SECURITY_TESTER", "propose_security_scope", Map.of("windowStart", "yesterday"))
                .content()).contains("ISO-8601");

        // A tool finding recorded from a report, then a review finding confirmed with evidence.
        UUID scopeId = UUID.fromString(future);
        ScanRow scan = new ScanRow(UUID.randomUUID(), project, scopeId, "TRIVY_SECRET", "{\"type\":\"SOURCE\",\"ref\":\"repository\"}",
                "source snapshot", null, null, "MANUAL", "RUNNING", null, st.id(), null, now, null);
        store.insertScan(scan);
        FindingService.Recorded recorded = findings.recordFromScan(scan, List.of(new NormalizedFinding("TRIVY_SECRET", "aws-key",
                "Secret in source: AWS key (app.ini)", "Category AWS", 798, Severity.HIGH, Map.of("target", "app.ini"),
                "TRIVY|secret|app.ini|aws-key|1")), "reports/trivy.json");
        assertThat(recorded.created()).hasSize(1);
        String toolKey = recorded.created().get(0);
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", Map.of("part", "findings")).content())
                .contains(toolKey).contains("TOOL");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", Map.of("part", "finding", "key", toolKey)).content())
                .contains("History:");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "read_security", Map.of("part", "scans")).content())
                .contains("TRIVY_SECRET");

        JsonNode review = s.post(base + "/security/review-findings", Map.of("category", "AUTHORIZATION", "title",
                "Admin page reachable by users", "description", "/admin answers 200 to a USER session.", "severity", "HIGH",
                "cwe", 285, "file", "web/admin.py", "line", 4)).json();
        String rid = review.get("id").asString();
        assertThat(review.get("confirmation").asString()).isEqualTo("AI_REVIEW");
        assertThat(s.post(base + "/security/review-findings", Map.of("category", "AUTHORIZATION", "title",
                "Admin page reachable by users", "description", "dup", "severity", "HIGH", "file", "web/admin.py", "line", 4))
                .status()).isEqualTo(409);
        assertThat(s.post(base + "/security/review-findings", Map.of("category", "MAGIC", "title", "x", "description", "y",
                "severity", "HIGH")).status()).isEqualTo(400);
        assertThat(s.post("/api/v1/security/findings/" + rid + "/defect", Map.of()).status()).isEqualTo(422);
        assertThat(s.post("/api/v1/security/findings/" + rid + "/confirm", Map.of("reproduction", "too short")).status())
                .isEqualTo(400);
        assertThat(s.post("/api/v1/security/findings/" + rid + "/confirm", Map.of("runId", UUID.randomUUID().toString())).status())
                .isEqualTo(400);
        assertThat(s.post("/api/v1/security/findings/" + rid + "/confirm", Map.of("toolFinding", "SF-9999")).status())
                .isEqualTo(400);
        assertThat(call(project, st.id(), "SECURITY_TESTER", "submit_review_finding", Map.of("confirm", review.get("key").asString(),
                "executionId", "not-a-uuid")).content()).contains("is not an ID");
        JsonNode confirmed = s.post("/api/v1/security/findings/" + rid + "/confirm", Map.of("reproduction",
                "Signed in as a USER and opened /admin; the page loaded with the user list.")).json();
        assertThat(confirmed.get("confirmation").asString()).isEqualTo("CONFIRMED");
        assertThat(s.post("/api/v1/security/findings/" + rid + "/confirm", Map.of("reproduction", "again")).status()).isEqualTo(422);

        // Lifecycle for the confirmed review finding: assign, fix, manual verification evidence.
        String rtr = "/api/v1/security/findings/" + rid + "/transitions";
        assertThat(s.post(rtr, Map.of("to", "ASSIGNED", "assigneeId", st.id().toString())).status())
                .as("the assignee must hold DEVELOPER").isEqualTo(400);
        assertThat(s.post(rtr, Map.of("to", "ASSIGNED", "assigneeId", dev.id().toString())).json().get("status").asString())
                .isEqualTo("ASSIGNED");
        TestHttp d = fx.login(dev);
        assertThat(d.post(rtr, Map.of("to", "IN_PROGRESS")).json().get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(d.post(rtr, Map.of("to", "FIXED", "fixCommit", "abcdef123456")).json().get("code").asString())
                .isEqualTo("UNKNOWN_COMMIT");
        assertThat(d.post(rtr, Map.of("to", "BOGUS")).status()).isEqualTo(400);
        assertThat(d.post(rtr, Map.of("to", "CLOSED")).json().get("code").asString()).isEqualTo("TRANSITION_NOT_ALLOWED");
        ToolProvider.Result devAgent = call(project, dev.id(), "DEVELOPER", "update_finding", Map.of("key", review.get("key")
                .asString(), "to", "REJECTED", "comment", "no"));
        assertThat(devAgent.content()).contains("Only the Security Tester");

        // Tool finding: rejection and the Owner's decisions.
        JsonNode tool = s.get(base + "/security/findings?q=" + toolKey).json().get(0);
        String ttr = "/api/v1/security/findings/" + tool.get("id").asString() + "/transitions";
        assertThat(s.post(ttr, Map.of("to", "ACCEPTED_RISK", "comment", "Rotated already; history only")).json().get("pendingOwner")
                .asBoolean()).isTrue();
        assertThat(s.post(ttr, Map.of("to", "DEFERRED", "comment", "again")).status()).isEqualTo(409);
        String decision = "/api/v1/security/findings/" + tool.get("id").asString() + "/owner-request/decision";
        assertThat(o.post(decision, Map.of("approve", false)).status()).isEqualTo(400);
        assertThat(o.post(decision, Map.of("approve", false, "comment", "Remove it from history")).json().get("status").asString())
                .isEqualTo("NEW");
        assertThat(o.post(decision, Map.of("approve", true)).status()).isEqualTo(409);
        assertThat(call(project, st.id(), "SECURITY_TESTER", "update_finding", Map.of("key", toolKey, "to", "REJECTED", "comment",
                "Test key from the documentation")).content()).contains("is now REJECTED");
        assertThat(call(project, st.id(), "SECURITY_TESTER", "update_finding", Map.of("key", toolKey)).content())
                .contains("Give 'to'");
        JsonNode detail = s.get("/api/v1/security/findings/" + tool.get("id").asString()).json();
        assertThat(detail.get("available")).isEmpty();
        assertThat(detail.get("requests").get(0).get("status").asString()).isEqualTo("REJECTED");

        // Filters and the report.
        assertThat(s.get(base + "/security/findings?confirmation=CONFIRMED").json()).hasSize(1);
        assertThat(s.get(base + "/security/findings?severity=HIGH&status=REJECTED&tool=TRIVY_SECRET").json()).hasSize(1);
        JsonNode report = s.get(base + "/security/report").json();
        assertThat(report.get("threatModel").get("version").asInt()).isEqualTo(2);
        assertThat(report.get("confirmedFindingsBySeverity").get("HIGH").get("open").asInt()).isEqualTo(1);
        assertThat(s.get(base + "/security/report?format=md").body()).contains("Admin page reachable by users")
                .contains("| TRIVY_SECRET | yes |");
        assertThat(fx.login(admin).get("/api/v1/admin/security/sonarqube").json().get("configured").asBoolean()).isFalse();
        assertThat(fx.login(admin).send("PUT", "/api/v1/admin/security/sonarqube", Map.of("baseUrl", "ftp://sonar"))
                .status()).isEqualTo(400);
        assertThat(fx.login(admin).send("PUT", "/api/v1/admin/security/sonarqube", Map.of("baseUrl", "https://sonar.example.com"))
                .status()).as("a token is needed the first time").isEqualTo(400);
    }
}
