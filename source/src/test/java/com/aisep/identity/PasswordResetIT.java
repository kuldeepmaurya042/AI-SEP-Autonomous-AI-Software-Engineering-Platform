package com.aisep.identity;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.SmtpTestServer;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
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

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("FR-AUTH-012")
class PasswordResetIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("reset");
    /** A real SMTP server on loopback: configuring SMTP is what enables self-service reset. */
    static final SmtpTestServer SMTP = new SmtpTestServer();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        java.util.Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("spring.mail.host", "127.0.0.1");
        props.put("spring.mail.port", Integer.toString(SMTP.port()));
        TestProperties.register(registry, props);
    }

    @org.junit.jupiter.api.AfterAll
    static void stopSmtp() {
        SMTP.close();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clear() {
        SMTP.clear();
    }

    private static SmtpTestServer.Message lastMail() {
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).until(() -> !SMTP.messages().isEmpty());
        return SMTP.messages().getLast();
    }

    private String tokenFromLastMail() {
        Matcher m = Pattern.compile("token=([A-Za-z0-9_-]+)").matcher(lastMail().text());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    @Test
    void resetLinkWorksOnceAndEndsExistingSessions() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp session = new TestHttp(port);
        session.login(user.username(), PASSWORD);

        TestHttp anonymous = new TestHttp(port);
        assertThat(anonymous.get("/api/v1/auth/password/reset-available").json().get("available").asBoolean()).isTrue();
        TestHttp.Response accepted = anonymous.post("/api/v1/auth/password/reset-request", Map.of("email", user.email()));
        assertThat(accepted.status()).isEqualTo(202);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).until(() -> SMTP.messages().size() == 1);
        assertThat(SMTP.messages().getFirst().to()).containsExactly(user.email());
        String token = tokenFromLastMail();
        byte[] stored = jdbc.sql("SELECT token_hash FROM password_reset_tokens WHERE user_id = :id")
                .param("id", user.id()).query(byte[].class).single();
        assertThat(new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain(token);

        assertThat(anonymous.post("/api/v1/auth/password/reset",
                Map.of("token", token, "newPassword", "Reset-Password-Works-1")).status()).isEqualTo(204);
        assertThat(session.get("/api/v1/auth/me").status()).as("old session revoked").isEqualTo(401);
        assertThat(new TestHttp(port).login(user.username(), "Reset-Password-Works-1").status()).isEqualTo(200);

        TestHttp.Response reused = anonymous.post("/api/v1/auth/password/reset",
                Map.of("token", token, "newPassword", "Another-Reset-Try-2"));
        assertThat(reused.status()).isEqualTo(400);
        assertThat(reused.json().get("code").asString()).isEqualTo("RESET_TOKEN_INVALID");
    }

    @Test
    void unknownAddressGetsTheSameAnswerAndNoMail() {
        TestHttp.Response response = new TestHttp(port).post("/api/v1/auth/password/reset-request",
                Map.of("email", "nobody@example.test"));
        assertThat(response.status()).isEqualTo(202);
        assertThat(SMTP.messages()).isEmpty();
    }

    @Test
    void expiredTokensAreRejected() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp http = new TestHttp(port);
        http.post("/api/v1/auth/password/reset-request", Map.of("email", user.email()));
        String token = tokenFromLastMail();
        jdbc.sql("UPDATE password_reset_tokens SET expires_at = now() - interval '1 minute' WHERE user_id = :id")
                .param("id", user.id()).update();

        assertThat(http.post("/api/v1/auth/password/reset",
                Map.of("token", token, "newPassword", "Too-Late-Password-3")).status()).isEqualTo(400);
    }
}
