package com.aisep.governance;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.governance.api.ContentGate;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.Map;
import java.util.Set;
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

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class OptInIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("optin");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired ContentGate gate;
    @Autowired AccessDecisions decisions;
    @Autowired com.aisep.ai.application.BudgetService budgets;
    @Autowired JdbcClient jdbc;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private static String scopeField(JsonNode optins, String scope, String field) {
        for (JsonNode s : optins.get("scopes")) {
            if (s.get("scope").asString().equals(scope)) {
                return s.get(field).isNull() ? null : s.get(field).asString();
            }
        }
        throw new AssertionError(scope);
    }

    @Test
    @Tag("FR-AIG-001") @Tag("FR-AIG-002") @Tag("FR-AIG-003") @Tag("FR-AIG-004") @Tag("FR-AIG-005") @Tag("BR-50")
    @Tag("FR-PRJ-010")
    void contentReachesTheProviderOnlyUnderAnApprovedUnrevokedScope() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary contributor = newUser(accounts, Role.USER, false, false);
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp o = login(owner);
        TestHttp c = login(contributor);
        TestHttp a = login(admin);
        UUID project = UUID.fromString(o.post("/api/v1/projects", Map.of("name", "Gated", "autonomyMode", "APPROVAL_BASED",
                "repositoryMode", "LOCAL")).json().get("id").asString());
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", contributor.id().toString(), "role", "CONTRIBUTOR"));

        JsonNode initial = o.get("/api/v1/projects/" + project + "/optins").json();
        assertThat(scopeField(initial, "REQ_DOCS", "status")).isEqualTo("NONE");
        assertThat(scopeField(initial, "SOURCE_CODE", "status")).isEqualTo("NONE");
        int disclosure = initial.get("currentDisclosure").get("version").asInt();
        assertThat(initial.get("currentDisclosure").get("text").asString()).isNotBlank();
        String firstVersion = jdbc.sql("SELECT text FROM optin_disclosures WHERE version = 1").query(String.class).single();
        assertThat(firstVersion).contains("Anthropic").contains("30 days").contains("What is sent").contains("Risks");
        assertThat(gate.allows(project, Set.of(ContentScope.REQ_DOCS))).isFalse();
        assertThatThrownBy(() -> gate.require(project, Set.of(ContentScope.REQ_DOCS))).isInstanceOf(ContentGate.ContentBlocked.class);
        assertThat(o.get("/api/v1/projects/" + project).json().get("ai").get("available").asBoolean()).isFalse();

        String req = "/api/v1/projects/" + project + "/optins/REQ_DOCS/request";
        assertThat(c.post(req, Map.of("disclosureVersion", disclosure)).status()).as("only the Owner requests").isEqualTo(403);
        assertThat(o.post(req, Map.of("disclosureVersion", disclosure + 7)).status()).as("stale disclosure").isEqualTo(409);
        assertThat(o.post(req, Map.of("disclosureVersion", disclosure)).status()).isEqualTo(201);
        assertThat(o.post(req, Map.of("disclosureVersion", disclosure)).status()).isEqualTo(409);
        assertThat(gate.allows(project, Set.of(ContentScope.REQ_DOCS))).as("requested is not approved").isFalse();

        JsonNode pending = a.get("/api/v1/admin/optin-requests?status=REQUESTED").json();
        String optInId = null;
        for (JsonNode r : pending) {
            if (r.get("projectId").asString().equals(project.toString())) {
                optInId = r.get("id").asString();
            }
        }
        assertThat(optInId).isNotNull();
        assertThat(o.post("/api/v1/admin/optin-requests/" + optInId + "/approve", Map.of("disclosureVersion", disclosure)).status())
                .as("only administrators decide").isEqualTo(403);
        assertThat(a.post("/api/v1/admin/optin-requests/" + optInId + "/approve", Map.of("disclosureVersion", disclosure + 1)).status())
                .as("must be the version the Owner accepted").isEqualTo(409);
        assertThat(a.post("/api/v1/admin/optin-requests/" + optInId + "/approve", Map.of("disclosureVersion", disclosure)).status())
                .isEqualTo(200);

        assertThat(gate.allows(project, Set.of(ContentScope.REQ_DOCS))).isTrue();
        assertThat(gate.allows(project, Set.of(ContentScope.REQ_DOCS, ContentScope.SOURCE_CODE))).as("source code not approved").isFalse();
        assertThat(o.get("/api/v1/projects/" + project).json().get("ai").get("available").asBoolean()).isTrue();
        AccessDecision decision = decisions.decide(AccessRequest.of(owner.id(), Operation.ANALYST_RUN, project)
                .withContent(Set.of(ContentScope.REQ_DOCS)));
        assertThat(decision).as("opt-in passes and no budget limits the owner").isEqualTo(new AccessDecision.Allow());
        budgets.set(owner.id(), com.aisep.ai.application.BudgetService.USER, owner.id(), java.math.BigDecimal.ZERO, 80);
        assertThat(decisions.decide(AccessRequest.of(owner.id(), Operation.ANALYST_RUN, project)))
                .as("budget used up (FR-AIU-006)").isEqualTo(new AccessDecision.Deny(AccessDecision.DenyReason.BUDGET_EXHAUSTED));
        budgets.remove(owner.id(), com.aisep.ai.application.BudgetService.USER, owner.id());
        assertThat(decisions.decide(AccessRequest.of(owner.id(), Operation.ANALYST_RUN, project)
                .withContent(Set.of(ContentScope.SOURCE_CODE))))
                .isEqualTo(new AccessDecision.Deny(AccessDecision.DenyReason.OPT_IN_MISSING));
        String approvedAudit = jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'OPTIN_APPROVED' AND project_id = :p")
                .param("p", project).query(String.class).single();
        assertThat(approvedAudit).contains("\"disclosureVersion\":" + disclosure).contains("REQ_DOCS");

        assertThat(a.post("/api/v1/admin/optin-requests/" + optInId + "/revoke", Map.of("comment", " ")).status()).isEqualTo(400);
        assertThat(a.post("/api/v1/admin/optin-requests/" + optInId + "/revoke", Map.of("comment", "Contract review")).status())
                .isEqualTo(200);
        assertThat(gate.allows(project, Set.of(ContentScope.REQ_DOCS))).as("revocation applies to the next check").isFalse();
        assertThat(o.post(req, Map.of("disclosureVersion", disclosure)).status()).as("may request again").isEqualTo(201);
    }

    @Test
    @Tag("FR-AIG-006")
    void disclosuresAreVersionedAndNeverRewritten() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp a = login(admin);
        int before = a.get("/api/v1/admin/disclosures").json().get(0).get("version").asInt();
        TestHttp.Response published = a.post("/api/v1/admin/disclosures",
                Map.of("text", "Updated terms: zero data retention agreement in place.", "providerMode", "Anthropic API (ZDR)"));
        assertThat(published.status()).isEqualTo(201);
        assertThat(published.json().get("version").asInt()).isEqualTo(before + 1);
        assertThat(login(user).post("/api/v1/admin/disclosures", Map.of("text", "x", "providerMode", "y")).status()).isEqualTo(403);
        assertThatThrownBy(() -> jdbc.sql("UPDATE optin_disclosures SET text = 'changed' WHERE version = 1").update())
                .rootCause().hasMessageContaining("permission denied");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'DISCLOSURE_PUBLISHED'").query(Long.class).single())
                .isGreaterThanOrEqualTo(1);
    }
}
