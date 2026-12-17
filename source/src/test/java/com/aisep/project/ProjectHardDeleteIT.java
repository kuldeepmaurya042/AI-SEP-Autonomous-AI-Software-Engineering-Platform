package com.aisep.project;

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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Hard delete needs a single-use destructive-operation authorization (BR-20, FR-APR-009). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("FR-PRJ-011") @Tag("BR-20") @Tag("FR-APR-009")
class ProjectHardDeleteIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("projectdelete");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;
    @Autowired com.aisep.platform.api.ArtifactStore artifacts;

    @Test
    void administratorDeletesAnArchivedProjectAndTheAuditTrailStays() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp o = new TestHttp(port);
        o.login(owner.username(), PASSWORD);
        TestHttp a = new TestHttp(port);
        a.login(admin.username(), PASSWORD);
        String id = o.post("/api/v1/projects", Map.of("name", "Doomed", "autonomyMode", "AUTONOMOUS", "repositoryMode", "LOCAL"))
                .json().get("id").asString();
        String keep = o.post("/api/v1/projects", Map.of("name", "Kept", "autonomyMode", "AUTONOMOUS", "repositoryMode", "LOCAL"))
                .json().get("id").asString();
        // Files of the project in several areas (DATA-08): an upload, run evidence, a release package.
        assertThat(a.put("/api/v1/admin/intake/scanner", Map.of("unscannedAcknowledged", true)).status()).isEqualTo(200);
        assertThat(o.upload("/api/v1/projects/" + id + "/documents", "spec.txt", "The shop sells tea.".getBytes(), Map.of()).status())
                .isEqualTo(201);
        artifacts.store("evidence/" + id + "/runs/r1/output.log", new java.io.ByteArrayInputStream("log".getBytes()), 100);
        artifacts.store("evidence/security/" + id + "/s1/report.json", new java.io.ByteArrayInputStream("{}".getBytes()), 100);
        artifacts.store("releases/" + id + "/rel/pkg.zip", new java.io.ByteArrayInputStream("zip".getBytes()), 100);
        artifacts.store("evidence/" + keep + "/runs/r2/output.log", new java.io.ByteArrayInputStream("other".getBytes()), 100);
        assertThat(a.delete("/api/v1/projects/" + id, null).status()).isEqualTo(403);
        o.post("/api/v1/projects/" + id + "/archive", Map.of());
        assertThat(o.delete("/api/v1/projects/" + id, null).status()).isEqualTo(403);
        assertThat(a.get("/api/v1/projects/" + id).json().get("allowedOperations").toString())
                .as("offered in the UI; the authorization is obtained as part of the delete").contains("PROJECT_HARD_DELETE");
        assertThat(a.delete("/api/v1/projects/" + id, null).status()).as("no authorization yet").isEqualTo(403);
        TestHttp.Response requested = a.post("/api/v1/projects/" + id + "/destructive-authorizations",
                Map.of("operation", "PROJECT_HARD_DELETE", "reason", "Customer asked for deletion"));
        assertThat(requested.status()).as(requested.body()).isEqualTo(201);
        String authorization = requested.json().get("id").asString();
        assertThat(a.delete("/api/v1/projects/" + id, null).status()).as("requested, not approved").isEqualTo(403);
        assertThat(o.post("/api/v1/destructive-authorizations/" + authorization + "/approve", Map.of()).status())
                .as("the Owner of an archived project may approve").isEqualTo(200);
        assertThat(a.delete("/api/v1/projects/" + id, null).status()).isEqualTo(204);
        assertThat(jdbc.sql("SELECT count(*) FROM projects WHERE id = :id").param("id", UUID.fromString(id)).query(Long.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM project_members WHERE project_id = :id").param("id", UUID.fromString(id))
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE project_id = :id").param("id", UUID.fromString(id))
                .query(Long.class).single()).isGreaterThanOrEqualTo(3);
        assertThat(a.get("/api/v1/projects/" + id).status()).isEqualTo(404);

        // The files go too, in every area; other projects' files stay.
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(() -> jdbc.sql(
                "SELECT count(*) FROM audit_log WHERE event_type = 'PROJECT_FILES_DELETED' AND project_id = :id")
                .param("id", UUID.fromString(id)).query(Long.class).single() == 1);
        assertThat(artifacts.exists("evidence/" + id)).isFalse();
        assertThat(artifacts.exists("evidence/security/" + id)).isFalse();
        assertThat(artifacts.exists("releases/" + id)).isFalse();
        assertThat(artifacts.exists("documents/" + id)).isFalse();
        assertThat(artifacts.exists("evidence/" + keep + "/runs/r2/output.log")).isTrue();
        assertThat(jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'PROJECT_FILES_DELETED'").query(String.class).single())
                .contains("\"files\":4");
    }
}
