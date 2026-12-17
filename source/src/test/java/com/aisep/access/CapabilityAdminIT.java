package com.aisep.access;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.Operation;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class CapabilityAdminIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("capadmin");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Capabilities capabilities;
    @Autowired AccessDecisions decisions;
    @Autowired JdbcClient jdbc;
    @Autowired com.aisep.project.application.ProjectService projects;

    private TestHttp signedIn(UserSummary user) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(user.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    @Test
    @Tag("FR-PRM-001") @Tag("FR-PRM-002")
    void grantAndRevokeAreAuditedWithOldAndNewValueAndAMandatoryRevocationReason() {
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        TestHttp admin = signedIn(adminUser);
        UserSummary target = newUser(accounts, Role.USER, false, false);
        String base = "/api/v1/admin/users/" + target.id() + "/capabilities";

        TestHttp.Response granted = admin.put(base + "/DEVELOPER", Map.of("reason", "Joins the build team"));
        assertThat(granted.json().get("changed").asBoolean()).isTrue();
        assertThat(admin.put(base + "/DEVELOPER_ACCESS", null).json().get("changed").asBoolean()).isFalse();

        TestHttp.Response noReason = admin.delete(base + "/DEVELOPER", null);
        assertThat(noReason.status()).isEqualTo(400);
        assertThat(noReason.json().get("code").asString()).isEqualTo("REASON_REQUIRED");
        assertThat(admin.delete(base + "/DEVELOPER", Map.of("reason", "  ")).status()).isEqualTo(400);

        TestHttp.Response revoked = admin.delete(base + "/DEVELOPER", Map.of("reason", "Moved to another team"));
        assertThat(revoked.json().get("changed").asBoolean()).isTrue();
        assertThat(admin.get(base).json().size()).isZero();

        var rows = jdbc.sql("SELECT actor_id, event_type, target_json FROM audit_log WHERE target_json LIKE :id"
                        + " AND event_type LIKE 'CAPABILITY_%' ORDER BY seq")
                .param("id", "%" + target.id() + "%")
                .query((rs, n) -> Map.of("actor", rs.getString(1), "type", rs.getString(2), "target", rs.getString(3)))
                .list();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("actor")).isEqualTo(adminUser.id().toString());
        assertThat(rows.get(0).get("target")).contains("\"capability\":\"DEVELOPER_ACCESS\"")
                .contains("\"oldValue\":false").contains("\"newValue\":true").contains("Joins the build team");
        assertThat(rows.get(1).get("type")).isEqualTo("CAPABILITY_REVOKED");
        assertThat(rows.get(1).get("target")).contains("\"oldValue\":true").contains("\"newValue\":false")
                .contains("Moved to another team");

        assertThat(admin.put(base + "/WIZARD", null).status()).isEqualTo(404);
        assertThat(admin.put("/api/v1/admin/users/" + UUID.randomUUID() + "/capabilities/TESTER", null).status())
                .isEqualTo(404);
        assertThat(admin.get("/api/v1/admin/capabilities").json().size()).isEqualTo(5);
    }

    @Test
    @Tag("FR-PRM-001")
    void everyCombinationOfTheFiveCapabilitiesCanBeHeld() {
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        UserSummary target = newUser(accounts, Role.USER, false, false);
        Capability[] all = Capability.values();
        for (int mask = 0; mask < 32; mask++) {
            Set<Capability> wanted = EnumSet.noneOf(Capability.class);
            for (int bit = 0; bit < all.length; bit++) {
                if ((mask & (1 << bit)) != 0) {
                    wanted.add(all[bit]);
                }
            }
            for (Capability c : all) {
                if (wanted.contains(c)) {
                    capabilities.grant(adminUser.id(), target.id(), c, null);
                } else {
                    capabilities.revoke(adminUser.id(), target.id(), c, "combination test");
                }
            }
            Set<Capability> held = capabilities.grantsOf(target.id()).stream()
                    .map(Capabilities.Grant::capability).collect(Collectors.toSet());
            assertThat(held).as("mask %d", mask).isEqualTo(wanted);
        }
    }

    @Test
    @Tag("FR-PRM-004")
    void usersSeeTheirOwnCapabilitiesButNotOthers() {
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        UserSummary other = newUser(accounts, Role.USER, false, false);
        capabilities.grant(adminUser.id(), user.id(), Capability.TESTER, null);
        TestHttp session = signedIn(user);
        JsonNode mine = session.get("/api/v1/me/access").json();
        assertThat(mine.get("capabilities").toString()).contains("TESTER_ACCESS");
        assertThat(mine.get("operations").toString()).contains("PROJECT_CREATE").doesNotContain("USER_CREATE");
        assertThat(session.get("/api/v1/admin/users/" + other.id() + "/capabilities").status()).isEqualTo(403);
        assertThat(signedIn(adminUser).get("/api/v1/me/access").json().get("operations").toString()).contains("USER_CREATE");
    }

    @Test
    @Tag("FR-PRM-005")
    void theCapabilityRegistryAndTheCatalogueAgree() {
        Map<Integer, String> registry = jdbc.sql("SELECT id, key FROM capabilities").query((rs, n) -> Map.entry(rs.getInt(1), rs.getString(2)))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertThat(registry).isEqualTo(Arrays.stream(Capability.values())
                .collect(Collectors.toMap(Capability::id, Capability::name)));
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO capabilities (id, key, label) VALUES (99, 'X_TEST', 'x')").update())
                .rootCause().hasMessageContaining("permission denied");
    }

    @Test
    @Tag("FR-PRM-003")
    void aRevocationTakesEffectForTheNextRequest() {
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        capabilities.grant(adminUser.id(), user.id(), Capability.TESTER, null);
        TestHttp session = signedIn(user);
        assertThat(session.get("/api/v1/me/access").json().get("capabilities").size()).isEqualTo(1);
        capabilities.revoke(adminUser.id(), user.id(), Capability.TESTER, "test");
        assertThat(session.get("/api/v1/me/access").json().get("capabilities").size()).isZero();
    }

    @Test
    @Tag("SEC-01") @Tag("ERR-02") @Tag("BR-02")
    void unknownProjectsAndMissingProjectContextAreDeniedAndDenialsAreAudited() {
        UserSummary user = newUser(accounts, Role.USER, false, false);
        // BR-02: only an active administrator grants, whatever path calls the service.
        assertThatThrownBy(() -> capabilities.grant(user.id(), user.id(), Capability.DEVELOPER, null))
                .isInstanceOf(com.aisep.shared.Errors.Forbidden.class);
        assertThatThrownBy(() -> capabilities.revoke(user.id(), user.id(), Capability.DEVELOPER, "self"))
                .isInstanceOf(com.aisep.shared.Errors.Forbidden.class);
        capabilities.grant(newUser(accounts, Role.ADMIN, false, false).id(), user.id(), Capability.DEVELOPER, null);
        UUID project = UUID.randomUUID();
        AccessDecision decision = decisions.decide(AccessRequest.of(user.id(), Operation.CODE_WRITE, project));
        assertThat(decision).isEqualTo(new AccessDecision.Deny(AccessDecision.DenyReason.PROJECT_NOT_FOUND));
        assertThat(decisions.decide(AccessRequest.of(user.id(), Operation.CODE_WRITE)))
                .isEqualTo(new AccessDecision.Deny(AccessDecision.DenyReason.PROJECT_REQUIRED));
        String audited = jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'ACCESS_DENIED' AND actor_id = :id ORDER BY seq LIMIT 1")
                .param("id", user.id()).query(String.class).single();
        assertThat(audited).contains("CODE_WRITE").contains("PROJECT_NOT_FOUND");
        // Without an approved opt-in the content is refused, also when the request names no content:
        // an AI operation always sends its own scope.
        var created = projects.create(user.id(), new com.aisep.project.application.ProjectService.CreateCommand(
                "Fail closed", null, null, com.aisep.project.api.AutonomyMode.APPROVAL_BASED, null,
                com.aisep.project.api.RepositoryMode.LOCAL));
        UUID real = created.row().id();
        assertThat(decisions.decide(AccessRequest.of(user.id(), Operation.ANALYST_RUN, real)
                .withContent(Set.of(com.aisep.access.api.ContentScope.REQ_DOCS))))
                .isEqualTo(new AccessDecision.Deny(AccessDecision.DenyReason.OPT_IN_MISSING));
        assertThat(decisions.decide(AccessRequest.of(user.id(), Operation.ANALYST_RUN, real)))
                .isEqualTo(new AccessDecision.Deny(AccessDecision.DenyReason.OPT_IN_MISSING));
        assertThatThrownBy(() -> decisions.require(AccessRequest.of(user.id(), Operation.USER_CREATE)))
                .isInstanceOf(com.aisep.access.api.AccessDenied.class);
    }
}
