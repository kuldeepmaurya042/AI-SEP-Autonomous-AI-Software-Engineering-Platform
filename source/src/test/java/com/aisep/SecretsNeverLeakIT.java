package com.aisep;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.identity.IdentityTestSupport;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.domain.Totp;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.SmtpTestServer;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FR-AUD-005 and SEC-24 across the whole application: after a run of operations that handle passwords,
 * reset tokens, MFA secrets, recovery codes and integration secrets, none of those values appears in any
 * column of any table (as text or as hex bytes), in the audit log, in the application log, or in any
 * response other than the one that hands the user their own secret once (MFA enrolment, recovery codes).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@ExtendWith(OutputCaptureExtension.class)
@Tag("FR-AUD-005")
@Tag("SEC-24")
class SecretsNeverLeakIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("secrets");
    static final SmtpTestServer SMTP = new SmtpTestServer();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("spring.mail.host", "127.0.0.1");
        props.put("spring.mail.port", Integer.toString(SMTP.port()));
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        SMTP.close();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;

    @Test
    void noSecretIsStoredLoggedAuditedOrReturned(CapturedOutput output) {
        Map<String, String> secrets = new LinkedHashMap<>();
        List<String> responses = new ArrayList<>();
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);

        // A wrong password typed at sign-in.
        String mistyped = "Mistyped-Pass-" + UUID.randomUUID();
        secrets.put("mistyped password", mistyped);
        responses.add(new TestHttp(port).login(user.username(), mistyped).body());

        // A password change.
        TestHttp session = new TestHttp(port);
        assertThat(session.login(user.username(), PASSWORD).status()).isEqualTo(200);
        String changed = "Changed-Pass-" + UUID.randomUUID();
        secrets.put("changed password", changed);
        TestHttp.Response change = session.post("/api/v1/auth/password/change",
                Map.of("currentPassword", PASSWORD, "newPassword", changed));
        assertThat(change.status()).as(change.body()).isEqualTo(200);
        responses.add(change.body());

        // A password reset: the token travels only in the e-mail; the new password is the user's.
        SMTP.clear();
        responses.add(new TestHttp(port).post("/api/v1/auth/password/reset-request", Map.of("email", user.email())).body());
        await().atMost(Duration.ofSeconds(10)).until(() -> !SMTP.messages().isEmpty());
        Matcher m = Pattern.compile("token=([A-Za-z0-9_-]+)").matcher(SMTP.messages().getLast().text());
        assertThat(m.find()).isTrue();
        String token = m.group(1);
        secrets.put("reset token", token);
        String reset = "Reset-Pass-" + UUID.randomUUID();
        secrets.put("reset password", reset);
        TestHttp.Response resetResponse = new TestHttp(port).post("/api/v1/auth/password/reset",
                Map.of("token", token, "newPassword", reset));
        assertThat(resetResponse.status()).isEqualTo(204);

        // MFA enrolment: the secret and recovery codes are shown to their owner once, never again.
        TestHttp mfa = new TestHttp(port);
        assertThat(mfa.login(user.username(), reset).status()).isEqualTo(200);
        String secret = mfa.post("/api/v1/auth/mfa/enrol/start", Map.of()).json().get("secret").asString();
        secrets.put("MFA secret", secret);
        String code = new Totp().codeAt(IdentityTestSupport.base32(secret), Instant.now());
        var confirmed = mfa.post("/api/v1/auth/mfa/enrol/confirm", Map.of("code", code)).json();
        String recovery = confirmed.get("recoveryCodes").get(0).asString();
        secrets.put("recovery code", recovery);
        responses.add(mfa.get("/api/v1/auth/me").body());

        // An integration secret set by an administrator.
        TestHttp adminHttp = new TestHttp(port);
        assertThat(adminHttp.login(admin.username(), PASSWORD).status()).isEqualTo(200);
        String smtpPassword = "Smtp-Secret-" + UUID.randomUUID();
        secrets.put("SMTP password", smtpPassword);
        long version = 0;
        for (var s : adminHttp.get("/api/v1/admin/settings").json()) {
            if (s.get("key").asString().equals("smtp")) {
                version = s.get("version").asLong();
            }
        }
        TestHttp.Response saved = adminHttp.put("/api/v1/admin/settings/smtp", Map.of("version", version, "values",
                Map.of("enabled", true, "host", "127.0.0.1", "port", SMTP.port(), "security", "NONE", "password", smtpPassword,
                        "from", "ops@example.test")));
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        responses.add(saved.body());
        responses.add(adminHttp.post("/api/v1/admin/integrations/smtp/test", Map.of()).body());
        responses.add(adminHttp.get("/api/v1/admin/settings").body());
        responses.add(adminHttp.get("/api/v1/admin/integrations").body());
        responses.add(adminHttp.get("/api/v1/admin/audit?limit=200").body());
        responses.add(adminHttp.get("/api/v1/admin/users/" + user.id()).body());

        List<String> tables = jdbc.sql("""
                        SELECT quote_ident(table_name) FROM information_schema.tables
                        WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                        """).query(String.class).list();
        assertThat(tables).hasSizeGreaterThan(90);
        String allAudit = String.join("\n", jdbc.sql("SELECT a::text FROM audit_log a").query(String.class).list());
        assertThat(allAudit).contains("PASSWORD_CHANGED").contains("SETTINGS_CHANGED");
        String log = output.getAll();

        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> e : secrets.entrySet()) {
            String value = e.getValue();
            String hex = HexFormat.of().formatHex(value.getBytes(StandardCharsets.UTF_8));
            for (String table : tables) {
                long hits = jdbc.sql("SELECT count(*) FROM " + table + " x WHERE strpos(x::text, :v) > 0 OR strpos(x::text, :h) > 0")
                        .param("v", value).param("h", hex).query(Long.class).single();
                if (hits > 0) {
                    found.add(e.getKey() + " in table " + table);
                }
            }
            if (allAudit.contains(value)) {
                found.add(e.getKey() + " in the audit log");
            }
            if (log.contains(value)) {
                found.add(e.getKey() + " in the application log");
            }
            for (String body : responses) {
                if (body.contains(value)) {
                    found.add(e.getKey() + " in a response: " + body.substring(0, Math.min(120, body.length())));
                }
            }
        }
        assertThat(found).isEmpty();
    }
}
