package com.aisep.identity;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.AuthenticationService;
import com.aisep.identity.domain.Totp;
import com.aisep.platform.api.SettingsService;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(IdentityTestSupport.ProbeEndpoints.class)
@Tag("FR-AUTH-001") @Tag("FR-AUTH-002") @Tag("FR-AUTH-003") @Tag("FR-AUTH-005") @Tag("FR-AUTH-006")
@Tag("FR-AUTH-008") @Tag("FR-AUTH-010") @Tag("FR-AUTH-011") @Tag("FR-AUTH-012") @Tag("FR-AUTH-013")
@Tag("FR-AUTH-014") @Tag("SEC-10") @Tag("SEC-12") @Tag("ERR-02")
class AuthenticationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("auth");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;
    @Autowired SettingsService settings;
    @Autowired ApplicationContext context;

    private TestHttp http() {
        return new TestHttp(port);
    }

    @Test
    void successfulLoginCreatesAHardenedSessionCookieAndChangesIdOnEachLogin() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp http = http();

        TestHttp.Response first = http.login(user.username(), PASSWORD);
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.json().get("state").asString()).isEqualTo("FULL");
        String sessionCookie = first.setCookies().stream().filter(c -> c.startsWith("AISEP_SESSION=")).findFirst().orElseThrow();
        assertThat(sessionCookie).contains("HttpOnly").contains("SameSite=Lax").contains("Path=/");
        String firstId = http.cookie("AISEP_SESSION").orElseThrow();

        http.login(user.username(), PASSWORD);
        assertThat(http.cookie("AISEP_SESSION").orElseThrow()).isNotEqualTo(firstId);
        assertThat(http.get("/api/v1/auth/me").json().get("user").get("username").asString()).isEqualTo(user.username());
        assertThat(http.get("/api/v1/test/full").status()).isEqualTo(200);
    }

    @Test
    void thereIsNoDefaultInMemoryUserAndNoHttpBasicSignIn() throws Exception {
        assertThat(context.getBeanNamesForType(UserDetailsService.class)).isEmpty();
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/api/v1/test/full"))
                .header("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString("user:guess".getBytes()))
                .build();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
        }
    }

    @Test
    void passwordsAreStoredAsArgon2id() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        String hash = jdbc.sql("SELECT password_hash FROM users WHERE id = :id").param("id", user.id()).query(String.class).single();
        assertThat(hash).startsWith("{argon2}$argon2id$").doesNotContain(PASSWORD);
    }

    @Test
    void failuresLookTheSameWhetherTheAccountExistsIsDisabledOrLocked() {
        UserSummary disabled = newUser(accounts, Role.USER, false, false);
        jdbc.sql("UPDATE users SET status = 'DISABLED' WHERE id = :id").param("id", disabled.id()).update();
        UserSummary locked = newUser(accounts, Role.USER, false, false);
        jdbc.sql("UPDATE users SET admin_locked = true WHERE id = :id").param("id", locked.id()).update();
        UserSummary normal = newUser(accounts, Role.USER, false, false);

        TestHttp.Response unknown = http().login("nobody-here", PASSWORD);
        TestHttp.Response wrong = http().login(normal.username(), "Wrong-Password-123");
        TestHttp.Response off = http().login(disabled.username(), PASSWORD);
        TestHttp.Response lockedOut = http().login(locked.username(), PASSWORD);

        for (TestHttp.Response r : new TestHttp.Response[] {unknown, wrong, off, lockedOut}) {
            assertThat(r.status()).isEqualTo(401);
            assertThat(r.json().get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
            assertThat(r.json().get("detail").asString()).isEqualTo("Invalid username or password.");
        }
    }

    @Test
    void accountLocksAfterFiveFailuresAndUnlocksWhenThePeriodEnds() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        for (int i = 0; i < 5; i++) {
            assertThat(http().login(user.username(), "Wrong-Password-123").status()).isEqualTo(401);
        }
        assertThat(http().login(user.username(), PASSWORD).status()).as("locked").isEqualTo(401);

        jdbc.sql("UPDATE users SET locked_until = now() - interval '1 second' WHERE id = :id").param("id", user.id()).update();
        assertThat(http().login(user.username(), PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void logoutEndsTheSession() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp http = http();
        http.login(user.username(), PASSWORD);

        assertThat(http.post("/api/v1/auth/logout", Map.of()).status()).isEqualTo(204);
        TestHttp.Response me = http.get("/api/v1/auth/me");
        assertThat(me.status()).isEqualTo(401);
        assertThat(me.json().get("code").asString()).isEqualTo("NOT_AUTHENTICATED");
    }

    @Test
    void stateChangingRequestsNeedTheCsrfHeader() {
        TestHttp http = http();
        http.get("/api/v1/system/info");
        TestHttp.Response response = http.postWithoutCsrf("/api/v1/auth/login", Map.of("username", "a", "password", "b"));
        assertThat(response.status()).isEqualTo(403);
        assertThat(response.json().get("code").asString()).isEqualTo("CSRF_REJECTED");
    }

    @Test
    void securityHeadersAreSent() {
        TestHttp.Response response = http().get("/api/v1/system/info");
        assertThat(response.header("Content-Security-Policy")).contains("default-src 'self'").contains("frame-ancestors 'none'")
                .doesNotContain("script-src 'self' 'unsafe-inline'");
        assertThat(response.header("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.header("X-Frame-Options")).isEqualTo("DENY");
        assertThat(response.header("Referrer-Policy")).isEqualTo("same-origin");
        assertThat(response.header("Permissions-Policy")).contains("camera=()");
    }

    @Test
    void temporaryPasswordMustBeChangedBeforeAnythingElse() {
        UserSummary user = newUser(accounts, Role.USER, true, false);
        TestHttp http = http();
        assertThat(http.login(user.username(), PASSWORD).json().get("state").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        assertThat(http.get("/api/v1/test/full").status()).isEqualTo(403);

        TestHttp.Response weak = http.post("/api/v1/auth/password/change",
                Map.of("currentPassword", PASSWORD, "newPassword", "password123"));
        assertThat(weak.status()).isEqualTo(422);
        assertThat(weak.json().get("code").asString()).isEqualTo("PASSWORD_POLICY");

        TestHttp.Response changed = http.post("/api/v1/auth/password/change",
                Map.of("currentPassword", PASSWORD, "newPassword", "A-Brand-New-Secret-77"));
        assertThat(changed.json().get("state").asString()).isEqualTo("FULL");
        assertThat(http.get("/api/v1/test/full").status()).isEqualTo(200);
    }

    @Test
    void passwordChangeEndsEveryOtherSession() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp laptop = http();
        TestHttp phone = http();
        laptop.login(user.username(), PASSWORD);
        phone.login(user.username(), PASSWORD);

        TestHttp.Response wrongCurrent = laptop.post("/api/v1/auth/password/change",
                Map.of("currentPassword", "Not-The-Password-1", "newPassword", "Another-Good-Secret-55"));
        assertThat(wrongCurrent.json().get("code").asString()).isEqualTo("CURRENT_PASSWORD_WRONG");

        assertThat(laptop.post("/api/v1/auth/password/change",
                Map.of("currentPassword", PASSWORD, "newPassword", "Another-Good-Secret-55")).status()).isEqualTo(200);
        assertThat(laptop.get("/api/v1/auth/me").status()).isEqualTo(200);
        assertThat(phone.get("/api/v1/auth/me").status()).isEqualTo(401);
    }

    @Test
    void mfaEnrolmentVerificationReplayProtectionAndRecoveryCodes() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        Totp totp = new Totp();
        TestHttp http = http();
        http.login(user.username(), PASSWORD);

        JsonNode enrolment = http.post("/api/v1/auth/mfa/enrol/start", Map.of()).json();
        byte[] secret = IdentityTestSupport.base32(enrolment.get("secret").asString());
        assertThat(enrolment.get("otpauthUri").asString()).startsWith("otpauth://totp/AI-SEP%3A");
        assertThat(http.post("/api/v1/auth/mfa/enrol/confirm", Map.of("code", "000000")).status()).isEqualTo(401);
        String enrolCode = totp.codeAt(secret, Instant.now());
        JsonNode confirmed = http.post("/api/v1/auth/mfa/enrol/confirm", Map.of("code", enrolCode)).json();
        assertThat(confirmed.get("recoveryCodes")).hasSize(10);
        String recovery = confirmed.get("recoveryCodes").get(0).asString();
        String secretColumn = jdbc.sql("SELECT secret_ciphertext FROM user_mfa WHERE user_id = :id")
                .param("id", user.id()).query(String.class).single();
        assertThat(secretColumn).startsWith("aisep:v1:");

        TestHttp second = http();
        assertThat(second.login(user.username(), PASSWORD).json().get("state").asString()).isEqualTo("MFA_PENDING");
        assertThat(second.get("/api/v1/test/full").status()).isEqualTo(403);
        String pendingId = second.cookie("AISEP_SESSION").orElseThrow();
        assertThat(second.post("/api/v1/auth/mfa/verify", Map.of("code", enrolCode)).status()).as("replay").isEqualTo(401);
        String nextCode = totp.codeAt(secret, Instant.now().plusSeconds(30));
        assertThat(second.post("/api/v1/auth/mfa/verify", Map.of("code", nextCode)).json().get("state").asString()).isEqualTo("FULL");
        assertThat(second.cookie("AISEP_SESSION").orElseThrow()).isNotEqualTo(pendingId);
        assertThat(second.get("/api/v1/test/full").status()).isEqualTo(200);

        TestHttp third = http();
        third.login(user.username(), PASSWORD);
        assertThat(third.post("/api/v1/auth/mfa/verify", Map.of("code", recovery)).status()).isEqualTo(200);
        TestHttp fourth = http();
        fourth.login(user.username(), PASSWORD);
        assertThat(fourth.post("/api/v1/auth/mfa/verify", Map.of("code", recovery)).status()).as("used once").isEqualTo(401);
    }

    @Test
    void enforcedMfaRequiresEnrolmentBeforeAccess() {
        settings.put(AuthenticationService.MFA_ENFORCEMENT_SETTING, "ALL", null);
        try {
            UserSummary user = newUser(accounts, Role.USER, false, false);
            TestHttp http = http();
            assertThat(http.login(user.username(), PASSWORD).json().get("state").asString()).isEqualTo("MFA_ENROLMENT_REQUIRED");
            assertThat(http.get("/api/v1/test/full").status()).isEqualTo(403);
            assertThat(http.post("/api/v1/auth/mfa/enrol/start", Map.of()).status()).isEqualTo(200);
        } finally {
            settings.put(AuthenticationService.MFA_ENFORCEMENT_SETTING, "NONE", null);
        }
    }

    @Test
    void administratorsGetAStrictCookieRequiredForAdminEndpoints() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        TestHttp http = http();
        TestHttp.Response login = http.login(admin.username(), PASSWORD);
        String adminCookie = login.setCookies().stream().filter(c -> c.startsWith("AISEP_ADMIN=")).findFirst().orElseThrow();
        assertThat(adminCookie).contains("SameSite=Strict").contains("Path=/api/v1/admin").contains("HttpOnly");

        assertThat(http.get("/api/v1/admin/test/ping").status()).isEqualTo(200);
        TestHttp crossSite = http.withSessionCookieOnly(port);
        TestHttp.Response withoutCookie = crossSite.get("/api/v1/admin/test/ping");
        assertThat(withoutCookie.status()).isEqualTo(403);
        assertThat(withoutCookie.json().get("code").asString()).isEqualTo("ADMIN_SESSION_REQUIRED");

        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp userHttp = http();
        userHttp.login(user.username(), PASSWORD);
        assertThat(userHttp.get("/api/v1/admin/test/ping").status()).isEqualTo(403);
    }

    @Test
    void selfServiceResetIsUnavailableWithoutSmtp() {
        assertThat(http().get("/api/v1/auth/password/reset-available").json().get("available").asBoolean()).isFalse();
        TestHttp.Response response = http().post("/api/v1/auth/password/reset-request", Map.of("email", "a@example.test"));
        assertThat(response.status()).isEqualTo(404);
        assertThat(response.json().get("code").asString()).isEqualTo("RESET_UNAVAILABLE");
    }

    @Test
    void loginEventsAreAudited() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        http().login(user.username(), "Wrong-Password-123");
        http().login(user.username(), PASSWORD);
        var events = jdbc.sql("SELECT event_type || ':' || outcome FROM audit_log WHERE actor_id = :id ORDER BY seq")
                .param("id", user.id()).query(String.class).list();
        assertThat(events).containsSubsequence("LOGIN_FAILURE:DENIED", "LOGIN_SUCCESS:SUCCESS");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE target_json LIKE :pw")
                .param("pw", "%" + PASSWORD + "%").query(Long.class).single()).isZero();
    }

    @Test
    @Tag("FR-AUTH-016")
    void loginGoesThroughTheIdentityProviderExtensionPoint() {
        var providers = context.getBeansOfType(com.aisep.identity.spi.IdentityProvider.class).values();
        assertThat(providers).extracting(com.aisep.identity.spi.IdentityProvider::id).containsExactly("local");
        UserSummary user = newUser(accounts, Role.USER, false, false);
        http().login(user.username(), PASSWORD);
        String target = jdbc.sql("SELECT target_json::text FROM audit_log WHERE actor_id = :id AND event_type = 'LOGIN_SUCCESS'")
                .param("id", user.id()).query(String.class).single();
        assertThat(target).contains("\"provider\"").contains("\"local\"");
    }
}
