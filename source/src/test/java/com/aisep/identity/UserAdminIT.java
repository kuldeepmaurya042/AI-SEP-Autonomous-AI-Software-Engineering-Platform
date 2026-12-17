package com.aisep.identity;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(IdentityTestSupport.ProbeEndpoints.class)
class UserAdminIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("useradmin");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JdbcClient jdbc;
    @Autowired JobScheduler jobs;

    private TestHttp signedIn(UserSummary user) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(user.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private TestHttp admin() {
        return signedIn(newUser(accounts, Role.ADMIN, false, false));
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }

    private JsonNode createUser(TestHttp admin, String username, Object capabilities) {
        TestHttp.Response response = admin.post("/api/v1/admin/users", Map.of(
                "username", username, "email", username + "@example.test", "displayName", "Name " + username,
                "role", "USER", "capabilities", capabilities));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json();
    }

    @Test
    @Tag("FR-USR-004") @Tag("FR-PRM-002")
    void adminCreatesAUserWithCapabilitiesAndATemporaryPasswordThatMustBeChanged() {
        TestHttp admin = admin();
        String username = unique("new");
        JsonNode created = createUser(admin, username, List.of("TESTER", "DOCUMENTATION_ACCESS"));
        assertThat(created.get("user").get("capabilities").toString()).contains("TESTER").contains("DOCUMENTATION");
        String temporary = created.get("temporaryPassword").asString();
        assertThat(temporary).hasSize(20);

        TestHttp user = new TestHttp(port);
        TestHttp.Response login = user.login(username, temporary);
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.json().get("state").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");

        UUID id = UUID.fromString(created.get("user").get("id").asString());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'CAPABILITY_GRANTED' AND target_json LIKE :id")
                .param("id", "%" + id + "%").query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'USER_CREATED' AND target_json LIKE :id")
                .param("id", "%" + id + "%").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE target_json LIKE :pw")
                .param("pw", "%" + temporary + "%").query(Long.class).single()).isZero();
    }

    @Test
    @Tag("FR-USR-004")
    void invitationByEmailNeedsSmtp() {
        TestHttp.Response response = admin().post("/api/v1/admin/users", Map.of(
                "username", unique("inv"), "email", unique("inv") + "@example.test", "displayName", "Invitee",
                "role", "USER", "credentialDelivery", "EMAIL_LINK"));
        assertThat(response.status()).isEqualTo(422);
        assertThat(response.json().get("code").asString()).isEqualTo("EMAIL_UNAVAILABLE");
    }

    @Test
    @Tag("FR-USR-009")
    void adminListsSearchesFiltersSortsAndPagesUsers() {
        TestHttp admin = admin();
        String tag = unique("flt");
        createUser(admin, tag + "a", List.of("TESTER"));
        createUser(admin, tag + "b", List.of());
        JsonNode c = createUser(admin, tag + "c", List.of("TESTER", "ARCHITECT"));
        admin.post("/api/v1/admin/users/" + c.get("user").get("id").asString() + "/deactivate", Map.of());

        JsonNode all = admin.get("/api/v1/admin/users?q=" + tag + "&sort=username,desc").json();
        assertThat(all.get("total").asLong()).isEqualTo(3);
        assertThat(all.get("items").get(0).get("username").asString()).isEqualTo(tag + "c");

        JsonNode testers = admin.get("/api/v1/admin/users?q=" + tag + "&capability=TESTER").json();
        assertThat(testers.get("total").asLong()).isEqualTo(2);

        JsonNode disabled = admin.get("/api/v1/admin/users?q=" + tag + "&status=DISABLED").json();
        assertThat(disabled.get("total").asLong()).isEqualTo(1);

        JsonNode never = admin.get("/api/v1/admin/users?q=" + tag + "&neverLoggedIn=true&role=USER").json();
        assertThat(never.get("total").asLong()).isEqualTo(3);

        JsonNode page = admin.get("/api/v1/admin/users?q=" + tag + "&size=2&page=1").json();
        assertThat(page.get("items").size()).isEqualTo(1);
        assertThat(page.get("page").asInt()).isEqualTo(1);

        assertThat(admin.get("/api/v1/admin/users?sort=password_hash").status()).isEqualTo(400);
        assertThat(admin.get("/api/v1/admin/users?q=%25").status()).isEqualTo(200);
    }

    @Test
    @Tag("FR-USR-005") @Tag("ERR-04") @Tag("FR-AUTH-003")
    void editsNeedTheCurrentVersionAndARoleChangeEndsTheUsersSessions() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        TestHttp targetSession = signedIn(target);
        String path = "/api/v1/admin/users/" + target.id();
        TestHttp.Response read = admin.get(path);
        String etag = read.header("ETag");
        assertThat(etag).isEqualTo("\"" + read.json().get("version").asLong() + "\"");

        assertThat(admin.send("PATCH", path, Map.of("displayName", "Renamed")).status()).isEqualTo(428);
        assertThat(admin.send("PATCH", path, Map.of("displayName", "Renamed"), "If-Match", "\"999\"").status()).isEqualTo(412);

        TestHttp.Response updated = admin.send("PATCH", path, Map.of("displayName", "Renamed", "role", "ADMIN"),
                "If-Match", etag);
        assertThat(updated.status()).as(updated.body()).isEqualTo(200);
        assertThat(updated.json().get("role").asString()).isEqualTo("ADMIN");
        assertThat(updated.header("ETag")).isNotEqualTo(etag);
        assertThat(targetSession.get("/api/v1/auth/me").status()).isEqualTo(401);
        assertThat(admin.send("PATCH", path, Map.of("displayName", "Again"), "If-Match", etag).status()).isEqualTo(412);
    }

    @Test
    @Tag("SEC-04")
    void requestBodiesCannotSetFieldsTheEndpointDoesNotDeclare() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        String path = "/api/v1/admin/users/" + target.id();
        String etag = admin.get(path).header("ETag");
        assertThat(admin.send("PATCH", path, Map.of("status", "DISABLED"), "If-Match", etag).status()).isEqualTo(400);
        assertThat(admin.send("PATCH", path, Map.of("passwordHash", "x"), "If-Match", etag).status()).isEqualTo(400);
        assertThat(admin.send("PATCH", path, Map.of("mfaEnabled", false), "If-Match", etag).status()).isEqualTo(400);
        assertThat(admin.post("/api/v1/admin/users", Map.of("id", UUID.randomUUID().toString(), "username", unique("x"),
                "email", unique("x") + "@example.test", "displayName", "X", "role", "USER")).status()).isEqualTo(400);
        TestHttp anonymous = new TestHttp(port);
        assertThat(anonymous.post("/api/v1/auth/login",
                Map.of("username", target.username(), "password", PASSWORD, "role", "ADMIN")).status()).isEqualTo(400);
        assertThat(admin.get(path).json().get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    @Tag("FR-USR-006") @Tag("FR-USR-012")
    void deactivationEndsSessionsAtOnceAndKeepsTheAccountAndItsHistory() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        TestHttp session = signedIn(target);
        assertThat(session.get("/api/v1/test/full").status()).isEqualTo(200);

        TestHttp.Response deactivated = admin.post("/api/v1/admin/users/" + target.id() + "/deactivate", Map.of());
        assertThat(deactivated.json().get("status").asString()).isEqualTo("DISABLED");
        assertThat(session.get("/api/v1/test/full").status()).isEqualTo(401);
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(401);

        admin.post("/api/v1/admin/users/" + target.id() + "/activate", Map.of());
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type IN ('USER_DEACTIVATED','USER_ACTIVATED') AND target_json LIKE :id")
                .param("id", "%" + target.id() + "%").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    @Tag("FR-USR-012")
    void usersCanNeverBeDeleted() {
        UserSummary target = newUser(accounts, Role.USER, false, false);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM users WHERE id = :id").param("id", target.id()).update())
                .rootCause().hasMessageContaining("permission denied");
        JdbcClient superuser = JdbcClient.create(EmbeddedPostgresSupport.superuser(DATABASE));
        assertThatThrownBy(() -> superuser.sql("DELETE FROM users WHERE id = :id").param("id", target.id()).update())
                .rootCause().hasMessageContaining("never deleted");
        assertThat(accounts.find(target.id())).isPresent();
    }

    @Test
    @Tag("FR-USR-007") @Tag("FR-AUTH-008")
    void adminLockIsIndependentOfFailedLoginLockingAndUnlockClearsBoth() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        TestHttp session = signedIn(target);
        admin.post("/api/v1/admin/users/" + target.id() + "/lock", Map.of());
        assertThat(session.get("/api/v1/test/full").status()).isEqualTo(401);
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(401);
        admin.post("/api/v1/admin/users/" + target.id() + "/unlock", Map.of());
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(200);

        for (int i = 0; i < 5; i++) {
            new TestHttp(port).login(target.username(), "Wrong-Password-" + i);
        }
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(401);
        TestHttp.Response unlocked = admin.post("/api/v1/admin/users/" + target.id() + "/unlock", Map.of());
        assertThat(unlocked.json().get("lockedUntil").isNull()).isTrue();
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(200);
    }

    @Test
    @Tag("FR-USR-008")
    void passwordResetByAdminGivesATemporaryPasswordAndEndsSessions() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        TestHttp session = signedIn(target);
        TestHttp.Response reset = admin.post("/api/v1/admin/users/" + target.id() + "/reset-password", Map.of());
        assertThat(reset.header("Cache-Control")).contains("no-store");
        String temporary = reset.json().get("temporaryPassword").asString();
        assertThat(session.get("/api/v1/test/full").status()).isEqualTo(401);
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).status()).isEqualTo(401);
        TestHttp.Response login = new TestHttp(port).login(target.username(), temporary);
        assertThat(login.json().get("state").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
    }

    @Test
    @Tag("FR-AUTH-015")
    void mfaResetRemovesEnrolmentIsAuditedAndEndsSessions() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        JdbcClient superuser = JdbcClient.create(EmbeddedPostgresSupport.superuser(DATABASE));
        superuser.sql("INSERT INTO user_mfa (user_id, secret_ciphertext, recovery_code_hashes, enrolled_at, updated_at)"
                + " VALUES (:id, 'aisep:v1:x', ARRAY['h1'], now(), now())").param("id", target.id()).update();
        superuser.sql("UPDATE users SET mfa_enabled = TRUE WHERE id = :id").param("id", target.id()).update();

        TestHttp.Response reset = admin.post("/api/v1/admin/users/" + target.id() + "/reset-mfa", Map.of());
        assertThat(reset.json().get("mfaEnabled").asBoolean()).isFalse();
        assertThat(jdbc.sql("SELECT count(*) FROM user_mfa WHERE user_id = :id").param("id", target.id())
                .query(Long.class).single()).isZero();
        String audit = jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'USER_MFA_RESET' AND target_json LIKE :id")
                .param("id", "%" + target.id() + "%").query(String.class).single();
        assertThat(audit).contains("\"wasEnrolled\":true");
        assertThat(new TestHttp(port).login(target.username(), PASSWORD).json().get("state").asString()).isEqualTo("FULL");
    }

    @Test
    @Tag("FR-AUTH-014")
    void adminSetsMfaEnforcementAndCoveredUsersMustEnrol() {
        TestHttp admin = admin();
        assertThat(admin.get("/api/v1/admin/security/mfa-enforcement").json().get("enforcement").asString()).isEqualTo("NONE");
        assertThat(admin.put("/api/v1/admin/security/mfa-enforcement", Map.of("enforcement", "ALL")).status()).isEqualTo(200);
        try {
            UserSummary user = newUser(accounts, Role.USER, false, false);
            assertThat(new TestHttp(port).login(user.username(), PASSWORD).json().get("state").asString())
                    .isEqualTo("MFA_ENROLMENT_REQUIRED");
            assertThat(admin.put("/api/v1/admin/security/mfa-enforcement", Map.of("enforcement", "SOMETIMES")).status())
                    .isEqualTo(400);
        } finally {
            admin.put("/api/v1/admin/security/mfa-enforcement", Map.of("enforcement", "NONE"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'MFA_ENFORCEMENT_CHANGED'")
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    @Tag("FR-USR-010")
    void activityShowsSignInsAndJobs() {
        TestHttp admin = admin();
        UserSummary target = newUser(accounts, Role.USER, false, false);
        signedIn(target);
        new TestHttp(port).login(target.username(), "Wrong-Password-1");
        jobs.submit(JobRequest.of("test.activity", ConcurrencyClass.SYSTEM, "{}").requestedBy(target.id()));
        JsonNode activity = admin.get("/api/v1/admin/users/" + target.id() + "/activity").json();
        List<String> keys = new ArrayList<>();
        activity.get("sections").forEach(s -> keys.add(s.get("key").asString()));
        assertThat(keys).startsWith("logins", "jobs");
        String body = activity.toString();
        assertThat(body).contains("Signed in").contains("Failed sign-in").contains("test.activity");
    }

    @Test
    @Tag("SEC-01") @Tag("ERR-02")
    void ordinaryUsersCannotReachAdministration() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp session = signedIn(user);
        TestHttp.Response response = session.get("/api/v1/admin/users");
        assertThat(response.status()).isEqualTo(403);
        assertThat(response.body()).doesNotContain("ROLE").doesNotContain("reason");
        assertThat(session.post("/api/v1/admin/users/" + user.id() + "/activate", Map.of()).status()).isEqualTo(403);
        assertThat(session.get("/api/v1/me/access").status()).isEqualTo(200);
    }
}
