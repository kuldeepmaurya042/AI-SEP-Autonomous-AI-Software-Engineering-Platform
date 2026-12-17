package com.aisep.platform.infrastructure.crypto;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.platform.api.CredentialCipher;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.sql.Timestamp;
import java.time.Instant;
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
import tools.jackson.databind.JsonNode;

/**
 * Master-key rotation (SEC-22). The application runs with the key ring {@code v1,v2} after the
 * operator appended v2; values written under v1 alone are found in every store, re-encrypted online,
 * and afterwards readable with v2 alone, so v1 can be removed.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class KeyRotationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("keyrotation");
    private static final String V1 = TestProperties.TEST_MASTER_KEYS;
    private static final String V2 = "v2:ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.crypto.master-keys", V1 + "," + V2);
        TestProperties.register(registry, props);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;
    @Autowired CredentialCipher cipher;

    @Test
    @Tag("SEC-22") @Tag("SEC-21") @Tag("DATA-06")
    void everyStoredCredentialIsReencryptedWithTheNewKeyWhileRunning() {
        CredentialCipher oldOnly = new AesGcmCredentialCipher(new CryptoProperties(V1));
        CredentialCipher newOnly = new AesGcmCredentialCipher(new CryptoProperties(V2));
        assertThat(cipher.currentKeyVersion()).isEqualTo(2);

        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp http = new TestHttp(port);
        assertThat(http.login(admin.username(), PASSWORD).status()).isEqualTo(200);
        UUID project = UUID.fromString(http.post("/api/v1/projects", Map.of("name", "Keys " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());

        // Values written before v2 was added: one in each store.
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.sql("INSERT INTO user_mfa (user_id, secret_ciphertext, updated_at) VALUES (:u, :s, :t)").param("u", admin.id())
                .param("s", oldOnly.encrypt("TOTP-SECRET", "user_mfa:" + admin.id())).param("t", now).update();
        jdbc.sql("""
                INSERT INTO scm_repositories (project_id, provider, base_url, auth_type, credential_sealed, credential_hint, connection_status,
                                              sync_status, created_by, created_at, updated_at)
                VALUES (:p, 'GITHUB', 'https://api.github.com', 'GITHUB_PAT', :c, '…abcd', 'UNVERIFIED', 'NOT_SYNCED', :u, :t, :t)
                """).param("p", project).param("c", oldOnly.encrypt("ghp_token", "scm_repositories:" + project)).param("u", admin.id())
                .param("t", now).update();
        jdbc.sql("INSERT INTO platform_settings (key, value, updated_at, version) VALUES ('runtime.smtp', CAST(:v AS jsonb), :t, 1)")
                .param("v", "{\"host\":\"mail.example.test\",\"password\":\"" + oldOnly.encrypt("smtp-pw", "platform_settings:runtime.smtp:password") + "\"}")
                .param("t", now).update();
        jdbc.sql("INSERT INTO platform_settings (key, value, updated_at, version) VALUES ('security.sonarqube', CAST(:v AS jsonb), :t, 0)")
                .param("v", "{\"baseUrl\":\"https://sonar.example.test\",\"tokenHint\":\"…oken\",\"tokenSealed\":\""
                        + oldOnly.encrypt("sonar-token", "platform_settings:security.sonarqube") + "\"}")
                .param("t", now).update();
        UUID scope = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO security_scopes (id, project_id, version_no, targets, tools, window_start, window_end, authorization_statement,
                                             status, created_by, created_at)
                VALUES (:id, :p, 1, CAST(:targets AS jsonb), '["ZAP"]', :t, :end, 'Authorized by the owner for the sandbox test environment.',
                        'DRAFT', :u, :t)
                """).param("id", scope).param("p", project).param("targets", "[{\"type\":\"TEST_ENVIRONMENT\",\"ref\":\"web\",\"label\":\"web\","
                        + "\"authHeaderName\":\"Authorization\",\"authSealed\":\"" + oldOnly.encrypt("Bearer abc", "security_scopes:" + scope) + "\"}]")
                .param("t", now).param("end", Timestamp.from(Instant.now().plusSeconds(3600))).param("u", admin.id()).update();

        TestHttp user = new TestHttp(port);
        assertThat(user.login(newUser(accounts, Role.USER, false, false).username(), PASSWORD).status()).isEqualTo(200);
        assertThat(user.get("/api/v1/admin/security/key-rotation").status()).isEqualTo(403);

        JsonNode before = http.get("/api/v1/admin/security/key-rotation").json();
        assertThat(before.get("currentKeyVersion").asInt()).isEqualTo(2);
        assertThat(before.get("onOlderKey").asInt()).isEqualTo(5);

        JsonNode after = http.post("/api/v1/admin/security/key-rotation", Map.of()).json();
        assertThat(after.get("onOlderKey").asInt()).isZero();
        assertThat(jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'CREDENTIALS_REENCRYPTED'").query(String.class).single())
                .contains("\"rewritten\":5").contains("\"remainingOnOlderKey\":0");

        // Readable with v2 alone: v1 can now be removed from AISEP_MASTER_KEYS.
        assertThat(newOnly.decrypt(jdbc.sql("SELECT secret_ciphertext FROM user_mfa WHERE user_id = :u").param("u", admin.id())
                .query(String.class).single(), "user_mfa:" + admin.id())).isEqualTo("TOTP-SECRET");
        assertThat(newOnly.decrypt(jdbc.sql("SELECT credential_sealed FROM scm_repositories WHERE project_id = :p").param("p", project)
                .query(String.class).single(), "scm_repositories:" + project)).isEqualTo("ghp_token");
        assertThat(newOnly.decrypt(jdbc.sql("SELECT value ->> 'password' FROM platform_settings WHERE key = 'runtime.smtp'")
                .query(String.class).single(), "platform_settings:runtime.smtp:password")).isEqualTo("smtp-pw");
        assertThat(newOnly.decrypt(jdbc.sql("SELECT value ->> 'tokenSealed' FROM platform_settings WHERE key = 'security.sonarqube'")
                .query(String.class).single(), "platform_settings:security.sonarqube")).isEqualTo("sonar-token");
        assertThat(newOnly.decrypt(jdbc.sql("SELECT targets -> 0 ->> 'authSealed' FROM security_scopes WHERE id = :id").param("id", scope)
                .query(String.class).single(), "security_scopes:" + scope)).isEqualTo("Bearer abc");
        assertThatThrownBy(() -> oldOnly.decrypt(jdbc.sql("SELECT credential_sealed FROM scm_repositories WHERE project_id = :p")
                .param("p", project).query(String.class).single(), "scm_repositories:" + project))
                .as("no longer on v1").isInstanceOf(RuntimeException.class);
        assertThat(jdbc.sql("SELECT version FROM platform_settings WHERE key = 'runtime.smtp'").query(Long.class).single())
                .as("re-encryption is not a settings change").isEqualTo(1);

        // A second run finds nothing to do.
        assertThat(http.post("/api/v1/admin/security/key-rotation", Map.of()).json().get("onOlderKey").asInt()).isZero();
    }
}
