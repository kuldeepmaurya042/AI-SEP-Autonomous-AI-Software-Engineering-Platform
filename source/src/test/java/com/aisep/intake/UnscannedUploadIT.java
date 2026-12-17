package com.aisep.intake;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.nio.charset.StandardCharsets;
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

/**
 * Without a configured scanner, uploads are refused until an administrator accepts unscanned files;
 * afterwards they are stored and marked UNSCANNED (FR-DOC-005).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class UnscannedUploadIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("unscanned");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, TestProperties.forDatabase(DATABASE));
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    @Test
    @Tag("FR-DOC-005")
    void unscannedUploadsNeedAnAdministratorsAcknowledgement() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        UUID project = UUID.fromString(o.post("/api/v1/projects", Map.of("name", "Unscanned", "autonomyMode", "APPROVAL_BASED",
                "repositoryMode", "LOCAL")).json().get("id").asString());
        byte[] text = "REQ-1 hello".getBytes(StandardCharsets.UTF_8);

        TestHttp.Response refused = o.upload("/api/v1/projects/" + project + "/documents", "a.txt", text, Map.of());
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.json().get("code").asString()).isEqualTo("SCANNER_NOT_ACKNOWLEDGED");

        TestHttp a = login(admin);
        assertThat(o.put("/api/v1/admin/intake/scanner", Map.of("unscannedAcknowledged", true)).status()).isEqualTo(403);
        JsonNode status = a.put("/api/v1/admin/intake/scanner", Map.of("unscannedAcknowledged", true)).json();
        assertThat(status.get("configured").asBoolean()).isFalse();
        assertThat(status.get("unscannedAcknowledged").asBoolean()).isTrue();

        TestHttp.Response stored = o.upload("/api/v1/projects/" + project + "/documents", "a.txt", text, Map.of());
        assertThat(stored.status()).as(stored.body()).isEqualTo(201);
        assertThat(stored.json().get("scanStatus").asString()).isEqualTo("UNSCANNED");
    }
}
