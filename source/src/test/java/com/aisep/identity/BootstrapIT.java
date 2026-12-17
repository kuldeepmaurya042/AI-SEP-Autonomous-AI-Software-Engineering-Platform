package com.aisep.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.platform.api.ArtifactStore;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.nio.file.Files;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Runs against a database with no users at all, as on a fresh installation. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(IdentityTestSupport.ProbeEndpoints.class)
@Tag("FR-USR-001")
@Tag("FR-USR-002")
@Tag("FR-USR-003")
class BootstrapIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("bootstrap");

    @DynamicPropertySource
    static void freshDatabase(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired ArtifactStore store;
    @Autowired JdbcClient jdbc;

    @Test
    void firstAdministratorIsCreatedOnceWithTheOneTimeTokenAndMustEnrolMfa() throws Exception {
        assertThat(store.exists("bootstrap/token")).isTrue();
        assertThat(Files.getPosixFilePermissions(store.pathFor("bootstrap/token")).toString()).isEqualTo("[OWNER_READ, OWNER_WRITE]");
        String token = Files.readString(store.pathFor("bootstrap/token")).trim();
        String storedHash = jdbc.sql("SELECT token_hash FROM bootstrap_state WHERE id = 1").query(String.class).single();
        assertThat(storedHash).startsWith("{argon2}$argon2id$").doesNotContain(token);
        TestHttp http = new TestHttp(port);
        assertThat(http.get("/api/v1/setup/status").json().get("setupRequired").asBoolean()).isTrue();

        Map<String, String> body = Map.of("token", "wrong-token", "username", "admin1", "email", "admin1@example.test",
                "displayName", "First Admin", "password", "Admin-Password-Strong-1");
        TestHttp.Response wrong = http.post("/api/v1/setup", body);
        assertThat(wrong.status()).isEqualTo(403);
        assertThat(wrong.json().get("code").asString()).isEqualTo("SETUP_TOKEN_INVALID");

        jdbc.sql("UPDATE bootstrap_state SET expires_at = now() - interval '1 minute'").update();
        assertThat(http.post("/api/v1/setup", withToken(body, token)).status()).as("expired").isEqualTo(403);
        jdbc.sql("UPDATE bootstrap_state SET expires_at = now() + interval '1 hour'").update();

        TestHttp.Response created = http.post("/api/v1/setup", withToken(body, token));
        assertThat(created.status()).isEqualTo(201);
        assertThat(http.get("/api/v1/setup/status").json().get("setupRequired").asBoolean()).isFalse();
        assertThat(store.exists("bootstrap/token")).isFalse();
        TestHttp.Response again = http.post("/api/v1/setup", withToken(body, token));
        assertThat(again.status()).isEqualTo(404);
        assertThat(again.json().get("code").asString()).isEqualTo("SETUP_CLOSED");

        TestHttp admin = new TestHttp(port);
        assertThat(admin.login("admin1", "Admin-Password-Strong-1").json().get("state").asString())
                .isEqualTo("MFA_ENROLMENT_REQUIRED");
        assertThat(admin.get("/api/v1/admin/test/ping").status()).isEqualTo(403);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'BOOTSTRAP_COMPLETED'")
                .query(Long.class).single()).isEqualTo(1);
    }

    private static Map<String, String> withToken(Map<String, String> body, String token) {
        Map<String, String> copy = new java.util.HashMap<>(body);
        copy.put("token", token);
        return copy;
    }
}
