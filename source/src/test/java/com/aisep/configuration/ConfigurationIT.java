package com.aisep.configuration;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.execution.DockerTestSupport;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.intake.FakeClamd;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.SmtpTestServer;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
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
 * Runtime settings and integrations end to end (FR-CFG-002, FR-CFG-003, FR-CFG-005, BR-32): changes
 * are versioned, validated, audited and take effect without a restart; secrets are stored encrypted
 * and never returned; every Test connection contacts the real service (a local SMTP server, a clamd
 * stand-in, the Docker engine over mutual TLS).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class ConfigurationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("configuration");
    private static final SmtpTestServer SMTP = new SmtpTestServer();
    private static final FakeClamd CLAMD = clamd();

    private static FakeClamd clamd() {
        try {
            return new FakeClamd();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.limits.builds", "4");
        props.put("aisep.security.public-base-url", "https://aisep.example.test");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() throws Exception {
        SMTP.close();
        CLAMD.close();
    }

    private static final tools.jackson.databind.json.JsonMapper JSON = tools.jackson.databind.json.JsonMapper.builder().build();

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private static JsonNode section(TestHttp admin, String key) {
        for (JsonNode s : admin.get("/api/v1/admin/settings").json()) {
            if (s.get("key").asString().equals(key)) {
                return s;
            }
        }
        throw new AssertionError("no section " + key);
    }

    private static JsonNode field(JsonNode section, String name) {
        for (JsonNode f : section.get("fields")) {
            if (f.get("name").asString().equals(name)) {
                return f;
            }
        }
        throw new AssertionError("no field " + name);
    }

    private static TestHttp.Response put(TestHttp admin, String key, long version, Map<String, Object> values) {
        return admin.put("/api/v1/admin/settings/" + key, Map.of("version", version, "values", values));
    }

    private long audits(String type) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = :t").param("t", type).query(Long.class).single();
    }

    @Test
    @Tag("FR-CFG-002") @Tag("NFR-CAP-02") @Tag("DATA-04")
    void administratorsChangeRuntimeSettingsWithVersionsValidationAndAudit() {
        TestHttp admin = login(newUser(accounts, Role.ADMIN, false, false));
        TestHttp user = login(newUser(accounts, Role.USER, false, false));
        assertThat(user.get("/api/v1/admin/settings").status()).isEqualTo(403);
        assertThat(user.put("/api/v1/admin/settings/limits", Map.of("version", 0, "values", Map.of("builds", 9))).status()).isEqualTo(403);

        List<String> keys = admin.get("/api/v1/admin/settings").json().valueStream().map(s -> s.get("key").asString()).toList();
        assertThat(keys).containsExactly("organization", "limits", "uploads", "rate-limits", "password-policy", "smtp", "malware-scanner", "audit");

        JsonNode limits = section(admin, "limits");
        assertThat(limits.get("version").asLong()).isZero();
        assertThat(field(limits, "builds").get("value").asInt()).as("default from application.yml").isEqualTo(4);
        assertThat(field(limits, "builds").get("overridden").asBoolean()).isFalse();

        long before = audits("SETTINGS_CHANGED");
        TestHttp.Response changed = put(admin, "limits", 0, Map.of("builds", 6, "scans", 3));
        assertThat(changed.status()).as(changed.body()).isEqualTo(200);
        assertThat(changed.json().get("version").asLong()).isEqualTo(1);
        assertThat(field(changed.json(), "builds").get("value").asInt()).isEqualTo(6);
        assertThat(field(changed.json(), "builds").get("overridden").asBoolean()).isTrue();
        assertThat(audits("SETTINGS_CHANGED")).isEqualTo(before + 1);
        JsonNode target = JSON.readTree(jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'SETTINGS_CHANGED' ORDER BY seq DESC LIMIT 1")
                .query(String.class).single());
        assertThat(target.get("section").asString()).isEqualTo("limits");
        assertThat(target.get("before").get("builds").asInt()).isEqualTo(4);
        assertThat(target.get("after").get("builds").asInt()).isEqualTo(6);

        TestHttp.Response stale = put(admin, "limits", 0, Map.of("builds", 7));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.json().get("detail").asString()).contains("now version 1");
        assertThat(put(admin, "limits", 1, Map.of("builds", 0)).status()).isEqualTo(400);
        assertThat(put(admin, "limits", 1, Map.of("builds", 201)).status()).isEqualTo(400);
        assertThat(put(admin, "limits", 1, Map.of("builds", "many")).status()).isEqualTo(400);
        assertThat(put(admin, "limits", 1, Map.of("nonsense", 1)).status()).isEqualTo(400);
        assertThat(admin.put("/api/v1/admin/settings/unknown", Map.of("version", 0, "values", Map.of())).status()).isEqualTo(404);

        Map<String, Object> reset = new HashMap<>();
        reset.put("builds", null);
        TestHttp.Response back = put(admin, "limits", 1, reset);
        assertThat(field(back.json(), "builds").get("value").asInt()).as("null returns to the default").isEqualTo(4);
        assertThat(field(back.json(), "scans").get("value").asInt()).isEqualTo(3);
        assertThat(audits("SETTINGS_CHANGED")).isEqualTo(before + 2);
    }

    @Test
    @Tag("FR-CFG-002") @Tag("FR-AUTH-007") @Tag("FR-DOC-004")
    void passwordAndUploadLimitsApplyAtOnce() {
        TestHttp admin = login(newUser(accounts, Role.ADMIN, false, false));
        UserSummary member = newUser(accounts, Role.USER, false, false);
        TestHttp user = login(member);

        long v = section(admin, "password-policy").get("version").asLong();
        assertThat(put(admin, "password-policy", v, Map.of("minLength", 20)).status()).isEqualTo(200);
        TestHttp.Response refused = user.post("/api/v1/auth/password/change",
                Map.of("currentPassword", PASSWORD, "newPassword", "Brand-New-Pass-77"));
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.json().get("detail").asString()).contains("at least 20");
        assertThat(put(admin, "password-policy", v + 1, Map.of("minLength", 7)).status()).as("floor of 8").isEqualTo(400);
        Map<String, Object> reset = new HashMap<>();
        reset.put("minLength", null);
        assertThat(put(admin, "password-policy", v + 1, reset).status()).isEqualTo(200);
        assertThat(user.post("/api/v1/auth/password/change", Map.of("currentPassword", PASSWORD, "newPassword", "Brand-New-Pass-77"))
                .status()).isEqualTo(200);

        // Uploads: the scanner is configured at runtime, then the per-file limit is lowered.
        long sv = section(admin, "malware-scanner").get("version").asLong();
        assertThat(put(admin, "malware-scanner", sv, Map.of("host", "127.0.0.1", "port", CLAMD.port())).status()).isEqualTo(200);
        UUID project = UUID.fromString(user.post("/api/v1/projects", Map.of("name", "Limits " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
        byte[] text = "Requirement text. ".repeat(90_000).getBytes(java.nio.charset.StandardCharsets.UTF_8); // ~1.6 MB
        assertThat(user.upload("/api/v1/projects/" + project + "/documents", "big.txt", text, Map.of()).status()).isEqualTo(201);
        long uv = section(admin, "uploads").get("version").asLong();
        assertThat(put(admin, "uploads", uv, Map.of("maxFileMb", 1)).status()).isEqualTo(200);
        TestHttp.Response tooBig = user.upload("/api/v1/projects/" + project + "/documents", "big2.txt", text, Map.of());
        assertThat(tooBig.status()).isEqualTo(413);
        assertThat(tooBig.json().get("detail").asString()).contains("1 MB");
        assertThat(put(admin, "uploads", uv + 1, Map.of("maxFileMb", 10, "maxProjectMb", 5)).status())
                .as("file limit above project limit").isEqualTo(400);
        assertThat(put(admin, "uploads", uv + 1, Map.of("maxFileMb", 2000)).status()).as("above the ceiling").isEqualTo(400);
    }

    @Test
    @Tag("FR-CFG-002") @Tag("FR-CFG-003") @Tag("BR-32") @Tag("SEC-24")
    void smtpIsConfiguredAtRuntimeWithAnEncryptedPasswordAndTested() {
        TestHttp admin = login(newUser(accounts, Role.ADMIN, false, false));
        UserSummary member = newUser(accounts, Role.USER, false, false);

        JsonNode smtp = integration(admin, "smtp");
        assertThat(smtp.get("configured").asBoolean()).as("no spring.mail.host in this test").isFalse();
        assertThat(admin.post("/api/v1/admin/integrations/smtp/test", Map.of()).json().get("lastCheck").get("status").asString())
                .isEqualTo("NOT_CONFIGURED");

        long v = section(admin, "smtp").get("version").asLong();
        assertThat(put(admin, "smtp", v, Map.of("enabled", true, "host", "")).status()).as("host needed").isEqualTo(400);
        String secret = "smtp-s3cret-" + UUID.randomUUID();
        TestHttp.Response saved = put(admin, "smtp", v, Map.of("enabled", true, "host", "127.0.0.1", "port", SMTP.port(),
                "security", "NONE", "password", secret, "from", "ops@example.test"));
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.body()).doesNotContain(secret);
        assertThat(field(saved.json(), "password").get("secretSet").asBoolean()).isTrue();
        assertThat(field(saved.json(), "password").get("value").isNull()).isTrue();
        assertThat(admin.get("/api/v1/admin/settings").body()).doesNotContain(secret);
        String stored = jdbc.sql("SELECT value::text FROM platform_settings WHERE key = 'runtime.smtp'").query(String.class).single();
        assertThat(stored).doesNotContain(secret).contains("127.0.0.1");
        String audit = jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'SETTINGS_CHANGED' ORDER BY seq DESC LIMIT 1")
                .query(String.class).single();
        assertThat(audit).doesNotContain(secret).contains("password");

        JsonNode tested = admin.post("/api/v1/admin/integrations/smtp/test", Map.of()).json();
        assertThat(tested.get("configured").asBoolean()).isTrue();
        assertThat(tested.get("lastCheck").get("status").asString()).isEqualTo("OK");
        assertThat(tested.get("lastCheck").get("detail").asString()).contains("127.0.0.1:" + SMTP.port());
        assertThat(integration(admin, "smtp").get("lastCheck").get("status").asString()).as("kept").isEqualTo("OK");

        // The runtime SMTP server delivers account e-mail, with the configured sender.
        SMTP.clear();
        new TestHttp(port).post("/api/v1/auth/password/reset-request", Map.of("email", member.email()));
        await().atMost(Duration.ofSeconds(10)).until(() -> !SMTP.messages().isEmpty());
        assertThat(SMTP.messages().get(0).to()).containsExactly(member.email());
        assertThat(SMTP.messages().get(0).from()).isEqualTo("ops@example.test");

        // A server that does not answer fails the check, with the reason; the failure is audited.
        int closed = freePort();
        long v2 = section(admin, "smtp").get("version").asLong();
        assertThat(put(admin, "smtp", v2, Map.of("port", closed)).status()).isEqualTo(200);
        long failures = jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'INTEGRATION_TESTED' AND outcome = 'FAILURE'")
                .query(Long.class).single();
        JsonNode failed = admin.post("/api/v1/admin/integrations/smtp/test", Map.of()).json().get("lastCheck");
        assertThat(failed.get("status").asString()).isEqualTo("FAILED");
        assertThat(failed.get("detail").asString()).isNotBlank().doesNotContain(secret);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'INTEGRATION_TESTED' AND outcome = 'FAILURE'")
                .query(Long.class).single()).isEqualTo(failures + 1);

        // Removing the stored secret falls back to the environment (none here).
        assertThat(put(admin, "smtp", v2 + 1, Map.of("password", "")).json().get("fields").toString()).contains("\"secretSet\":false");
    }

    @Test
    @Tag("FR-CFG-003") @Tag("BR-32")
    void scannerExecutionHostAndAiProviderAreTestedAgainstTheRealServices() {
        TestHttp admin = login(newUser(accounts, Role.ADMIN, false, false));
        assertThat(login(newUser(accounts, Role.USER, false, false)).post("/api/v1/admin/integrations/clamav/test", Map.of()).status())
                .isEqualTo(403);
        List<String> names = admin.get("/api/v1/admin/integrations").json().valueStream().map(i -> i.get("name").asString()).toList();
        assertThat(names).contains("smtp", "clamav", "sonarqube", "execution-host", "anthropic");

        long v = section(admin, "malware-scanner").get("version").asLong();
        put(admin, "malware-scanner", v, Map.of("host", "127.0.0.1", "port", CLAMD.port()));
        JsonNode clam = admin.post("/api/v1/admin/integrations/clamav/test", Map.of()).json().get("lastCheck");
        assertThat(clam.get("status").asString()).isEqualTo("OK");
        assertThat(clam.get("detail").asString()).contains("PONG");
        put(admin, "malware-scanner", v + 1, Map.of("port", freePort(), "timeoutSeconds", 2));
        assertThat(admin.post("/api/v1/admin/integrations/clamav/test", Map.of()).json().get("lastCheck").get("status").asString())
                .isEqualTo("FAILED");
        put(admin, "malware-scanner", v + 2, Map.of("port", CLAMD.port()));

        JsonNode docker = admin.post("/api/v1/admin/integrations/execution-host/test", Map.of()).json().get("lastCheck");
        assertThat(docker.get("status").asString()).as(docker.toString()).isEqualTo("OK");
        assertThat(docker.get("detail").asString()).contains("Docker Engine").contains("mutual TLS");

        assertThat(admin.post("/api/v1/admin/integrations/anthropic/test", Map.of()).json().get("lastCheck").get("status").asString())
                .as("no API key in the build workspace").isEqualTo("NOT_CONFIGURED");
        assertThat(admin.post("/api/v1/admin/integrations/sonarqube/test", Map.of()).json().get("lastCheck").get("status").asString())
                .isEqualTo("NOT_CONFIGURED");
        assertThat(admin.post("/api/v1/admin/integrations/nothing/test", Map.of()).status()).isEqualTo(404);
    }

    @Test
    @Tag("FR-CFG-005") @Tag("NFR-LIC-01")
    void theLicenceNoticeNamesTheConfiguredLegalOwner() {
        TestHttp admin = login(newUser(accounts, Role.ADMIN, false, false));
        TestHttp anonymous = new TestHttp(port);
        JsonNode about = anonymous.get("/api/v1/system/about").json();
        assertThat(about.get("product").asString()).isEqualTo("AI-SEP");
        assertThat(about.get("licence").asString()).contains("not configured").doesNotContain("@OWNER@").doesNotContain("@YEAR@");

        long v = section(admin, "organization").get("version").asLong();
        assertThat(put(admin, "organization", v, Map.of("legalOwner", "Example Systems Pvt. Ltd.")).status()).isEqualTo(200);
        assertThat(put(admin, "organization", v + 1, Map.of("legalOwner", "Line one\nline two")).status()).isEqualTo(400);
        about = anonymous.get("/api/v1/system/about").json();
        assertThat(about.get("legalOwner").asString()).isEqualTo("Example Systems Pvt. Ltd.");
        assertThat(about.get("licence").asString()).contains("Copyright (c) ").contains("Example Systems Pvt. Ltd.");
    }

    private static JsonNode integration(TestHttp admin, String name) {
        for (JsonNode i : admin.get("/api/v1/admin/integrations").json()) {
            if (i.get("name").asString().equals(name)) {
                return i;
            }
        }
        throw new AssertionError("no integration " + name);
    }

    private static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
