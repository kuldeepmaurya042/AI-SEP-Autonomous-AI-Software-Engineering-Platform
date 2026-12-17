package com.aisep.dashboard;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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

/** The administrator and user dashboards show only permitted data (FR-DSH-001, FR-DSH-002; M17 acceptance). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class DashboardIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("dashboard");
    static final List<String> INDICATORS = List.of("users", "projects", "jobs", "agent-sessions", "ai-spend", "opt-ins", "approvals",
            "execution-host", "security-events", "uploads", "storage", "notifications");
    static final List<String> PANELS = List.of("my-projects", "awaiting-answer", "awaiting-decision", "my-jobs", "execution-progress",
            "test-results", "open-defects", "security-findings", "release-readiness", "my-ai-usage");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired ProjectLifecycle lifecycle;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private UUID projectWithPendingBaseline(TestHttp owner, String name) {
        UUID id = UUID.fromString(owner.post("/api/v1/projects", Map.of("name", name, "autonomyMode", "APPROVAL_BASED",
                "repositoryMode", "LOCAL")).json().get("id").asString());
        lifecycle.transition(id, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "test");
        owner.post("/api/v1/projects/" + id + "/requirements", Map.of("type", "FUNCTIONAL", "text", "Customers can order coffee.",
                "priority", "MUST", "acceptanceCriteria", "Given a customer, when they order, then the order exists"));
        TestHttp.Response draft = owner.post("/api/v1/projects/" + id + "/baseline-draft", Map.of("summary", "Release 1"));
        assertThat(draft.status()).as(draft.body()).isIn(200, 201);
        return id;
    }

    private static Map<String, JsonNode> panels(TestHttp h) {
        TestHttp.Response r = h.get("/api/v1/dashboard/me");
        assertThat(r.status()).as(r.body()).isEqualTo(200);
        Map<String, JsonNode> m = new LinkedHashMap<>();
        r.json().get("panels").forEach(p -> m.put(p.get("key").asString(), p));
        return m;
    }

    private static String rows(JsonNode panel) {
        return panel.get("rows").toString();
    }

    @Test
    @Tag("FR-DSH-002")
    void eachUserSeesTenPanelsWithOnlyTheirOwnPermittedProjects() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        UserSummary other = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        TestHttp v = login(viewer);
        TestHttp x = login(other);
        UUID mine = projectWithPendingBaseline(o, "Coffee " + UUID.randomUUID().toString().substring(0, 4));
        UUID theirs = projectWithPendingBaseline(x, "Secret " + UUID.randomUUID().toString().substring(0, 4));
        o.post("/api/v1/projects/" + mine + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));

        Map<String, JsonNode> ownerPanels = panels(o);
        assertThat(ownerPanels.keySet()).containsExactlyElementsOf(PANELS);
        assertThat(rows(ownerPanels.get("my-projects"))).contains(mine.toString()).doesNotContain(theirs.toString())
                .contains("Owner");
        assertThat(rows(ownerPanels.get("awaiting-decision"))).contains("Requirement baseline").contains(mine.toString())
                .doesNotContain(theirs.toString());
        assertThat(ownerPanels.get("awaiting-decision").get("total").asInt()).isEqualTo(1);
        assertThat(rows(ownerPanels.get("my-ai-usage"))).contains("Spent in").contains("no personal budget set");
        for (String key : List.of("awaiting-answer", "execution-progress", "test-results", "open-defects", "security-findings")) {
            assertThat(ownerPanels.get(key).get("rows")).as(key).isEmpty();
            assertThat(ownerPanels.get(key).get("empty").asString()).as(key).isNotBlank();
        }

        Map<String, JsonNode> viewerPanels = panels(v);
        assertThat(rows(viewerPanels.get("my-projects"))).contains(mine.toString()).contains("Viewer").doesNotContain(theirs.toString());
        assertThat(viewerPanels.get("awaiting-decision").get("rows")).as("viewers never decide").isEmpty();

        Map<String, JsonNode> otherPanels = panels(x);
        assertThat(rows(otherPanels.get("my-projects"))).contains(theirs.toString()).doesNotContain(mine.toString());
        assertThat(rows(otherPanels.get("awaiting-decision"))).contains(theirs.toString()).doesNotContain(mine.toString());

        Map<String, JsonNode> adminPanels = panels(login(admin));
        assertThat(adminPanels.get("my-projects").get("rows")).as("own memberships only, even for an administrator").isEmpty();
        assertThat(adminPanels.get("awaiting-decision").get("rows")).isEmpty();
        assertThat(new TestHttp(port).get("/api/v1/dashboard/me").status()).isEqualTo(401);
    }

    @Test
    @Tag("FR-DSH-001")
    void administratorsSeeTwelveIndicatorsAndOthersAreRefused() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp u = login(user);
        assertThat(new TestHttp(port).login(user.username(), "wrong-password-0000").status()).isEqualTo(401);
        projectWithPendingBaseline(u, "Tea " + UUID.randomUUID().toString().substring(0, 4));
        assertThat(u.get("/api/v1/dashboard/admin").status()).isEqualTo(403);

        TestHttp.Response r = login(admin).get("/api/v1/dashboard/admin");
        assertThat(r.status()).as(r.body()).isEqualTo(200);
        JsonNode indicators = r.json().get("indicators");
        List<String> keys = new ArrayList<>();
        Map<String, JsonNode> byKey = new LinkedHashMap<>();
        indicators.forEach(i -> {
            keys.add(i.get("key").asString());
            byKey.put(i.get("key").asString(), i);
        });
        assertThat(keys).containsExactlyElementsOf(INDICATORS);
        for (JsonNode i : indicators) {
            assertThat(i.get("status").asString()).isIn("OK", "INFO", "WARNING", "ALERT");
            assertThat(i.get("headline").asString()).isNotBlank();
            assertThat(i.get("title").asString()).isNotEqualTo("Indicator unavailable");
        }
        assertThat(byKey.get("users").get("metrics").toString()).contains("Administrators");
        assertThat(byKey.get("projects").get("metrics").toString()).contains("Baseline pending");
        assertThat(byKey.get("approvals").get("headline").asString()).matches("[1-9][0-9]* pending");
        assertThat(byKey.get("security-events").get("metrics").toString()).containsPattern("\"Failed sign-ins\",\"value\":\"[1-9]");
        assertThat(byKey.get("storage").get("headline").asString()).endsWith("% free");
        assertThat(byKey.get("execution-host").get("headline").asString()).startsWith("Container engine");
        assertThat(byKey.get("ai-spend").get("metrics").toString()).contains("Anthropic API key");
        assertThat(byKey.get("notifications").get("metrics").toString()).contains("Not configured (in-app only)");
        assertThat(byKey.get("uploads").get("metrics").toString()).contains("Malware scanning");
    }
}
