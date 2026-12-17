package com.aisep.dashboard;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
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

/** Administrators search, export and verify the audit log (FR-AUD-003, FR-AUD-004; D-197). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class AuditAdminIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("auditadmin");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    @Test
    @Tag("FR-AUD-003") @Tag("FR-AUD-004")
    void administratorsSearchExportAndVerifyTheAuditLog() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp a = login(admin);
        TestHttp u = login(user);
        String name = "=HYPERLINK(\"x\") " + UUID.randomUUID().toString().substring(0, 4);
        UUID project = UUID.fromString(u.post("/api/v1/projects", Map.of("name", name, "autonomyMode", "APPROVAL_BASED",
                "repositoryMode", "LOCAL")).json().get("id").asString());

        // Non-administrators are refused every audit endpoint.
        assertThat(u.get("/api/v1/admin/audit").status()).isEqualTo(403);
        assertThat(u.get("/api/v1/admin/audit/export").status()).isEqualTo(403);
        assertThat(u.post("/api/v1/admin/audit/verify", Map.of()).status()).isEqualTo(403);

        // Search with filters, newest first.
        JsonNode created = a.get("/api/v1/admin/audit?eventType=PROJECT_CREATED&projectId=" + project).json();
        assertThat(created.get("total").asLong()).isEqualTo(1);
        JsonNode record = created.get("items").get(0);
        assertThat(record.get("actorId").asString()).isEqualTo(user.id().toString());
        assertThat(record.get("projectId").asString()).isEqualTo(project.toString());
        JsonNode byActor = a.get("/api/v1/admin/audit?actorId=" + user.id() + "&size=500").json();
        assertThat(byActor.get("size").asInt()).as("page size clamped").isEqualTo(200);
        assertThat(byActor.get("items")).allSatisfy(r -> assertThat(r.get("actorId").asString()).isEqualTo(user.id().toString()));
        long first = byActor.get("items").get(0).get("seq").asLong();
        long last = byActor.get("items").get(byActor.get("items").size() - 1).get("seq").asLong();
        assertThat(first).isGreaterThanOrEqualTo(last);
        assertThat(a.get("/api/v1/admin/audit?from=2026-01-01T00:00:00Z&to=2026-01-02T00:00:00Z").json().get("total").asLong()).isZero();
        assertThat(a.get("/api/v1/admin/audit?from=yesterday").status()).isEqualTo(400);
        assertThat(a.get("/api/v1/admin/audit?eventType=drop%20table").status()).isEqualTo(400);

        // CSV export: header, quoting, no formula cells; the export itself is audited.
        TestHttp.Response csv = a.get("/api/v1/admin/audit/export?projectId=" + project);
        assertThat(csv.status()).isEqualTo(200);
        assertThat(csv.header("Content-Type")).startsWith("text/csv");
        assertThat(csv.header("Content-Disposition")).contains("ai-sep-audit.csv");
        String[] lines = csv.body().split("\r\n");
        assertThat(lines[0]).isEqualTo("seq,occurred_at,actor_id,actor_type,event_type,project_id,outcome,correlation_id,target");
        assertThat(csv.body()).contains("\"PROJECT_CREATED\"").contains(project.toString());
        assertThat(csv.body()).doesNotContain(",\"=HYPERLINK");
        assertThat(a.get("/api/v1/admin/audit?eventType=AUDIT_EXPORTED").json().get("total").asLong()).isEqualTo(1);

        // Hash-chain verification over the whole log.
        JsonNode verified = a.post("/api/v1/admin/audit/verify", Map.of()).json();
        assertThat(verified.get("intact").asBoolean()).isTrue();
        assertThat(verified.get("recordsChecked").asLong()).isPositive();
        assertThat(verified.get("firstBrokenSeq").isNull()).isTrue();
        assertThat(a.get("/api/v1/admin/audit?eventType=AUDIT_CHAIN_VERIFIED").json().get("items").get(0).get("outcome").asString())
                .isEqualTo("SUCCESS");
    }
}
