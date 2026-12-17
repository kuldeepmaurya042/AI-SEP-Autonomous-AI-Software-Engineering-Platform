package com.aisep.project;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class ProjectIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("project");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Capabilities capabilities;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired JdbcClient jdbc;

    private record Session(UserSummary user, TestHttp http) {}

    private Session session(Role role) {
        UserSummary user = newUser(accounts, role, false, false);
        TestHttp http = new TestHttp(port);
        assertThat(http.login(user.username(), PASSWORD).status()).isEqualTo(200);
        return new Session(user, http);
    }

    private JsonNode createProject(Session owner, String name) {
        TestHttp.Response r = owner.http().post("/api/v1/projects",
                Map.of("name", name, "description", "Test project", "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL"));
        assertThat(r.status()).as(r.body()).isEqualTo(201);
        return r.json();
    }

    private static String path(JsonNode project) {
        return "/api/v1/projects/" + project.get("id").asString();
    }

    private static List<String> allowed(JsonNode view) {
        List<String> ops = new ArrayList<>();
        view.get("allowedOperations").forEach(n -> ops.add(n.asString()));
        return ops;
    }

    private void addMember(Session owner, JsonNode project, UserSummary user, String role) {
        TestHttp.Response r = owner.http().post(path(project) + "/members", Map.of("userId", user.id().toString(), "role", role));
        assertThat(r.status()).as(r.body()).isEqualTo(201);
    }

    private void moveTo(UUID project, ProjectState... path) {
        ProjectState from = ProjectState.DRAFT;
        for (ProjectState to : path) {
            lifecycle.transition(project, from, to, null, "test");
            from = to;
        }
    }

    @Test
    @Tag("FR-PRJ-001") @Tag("FR-PRJ-010") @Tag("FR-PRM-006")
    void creatorBecomesOwnerOfADraftProjectWithDefaults() {
        Session owner = session(Role.USER);
        JsonNode p = createProject(owner, "Payment Gateway");
        assertThat(p.get("key").asString()).isEqualTo("PAYMEN");
        assertThat(p.get("state").asString()).isEqualTo("DRAFT");
        assertThat(p.get("myRole").asString()).isEqualTo("OWNER");
        assertThat(p.get("settings").get("targetScope").size()).isEqualTo(5);
        assertThat(p.get("ai").get("available").asBoolean()).isFalse();
        assertThat(p.get("ai").get("reason").asString()).contains("opt-in");
        assertThat(allowed(p)).contains("PROJECT_UPDATE", "MEMBER_MANAGE", "REQUIREMENT_EDIT")
                .doesNotContain("ANALYST_RUN", "CODE_WRITE", "PROJECT_RESTORE");
        assertThat(createProject(owner, "Payment Gateway").get("key").asString()).isEqualTo("PAYMEN2");
        assertThat(owner.http().post("/api/v1/projects", Map.of("name", "X", "key", "PAYMEN", "autonomyMode", "AUTONOMOUS",
                "repositoryMode", "LOCAL")).status()).isEqualTo(409);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'PROJECT_CREATED' AND actor_id = :u")
                .param("u", owner.user().id()).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    @Tag("FR-PRJ-003") @Tag("FR-PRJ-004") @Tag("SEC-02") @Tag("ERR-02")
    void usersSeeOnlyTheirProjectsAndEveryProjectEndpointResistsIdor() {
        Session owner = session(Role.USER);
        Session stranger = session(Role.USER);
        Session viewer = session(Role.USER);
        JsonNode p = createProject(owner, "Secret Project");
        addMember(owner, p, viewer.user(), "VIEWER");
        String base = path(p);
        String etag = owner.http().get(base).header("ETag");

        assertThat(stranger.http().get("/api/v1/projects?q=Secret").json().get("total").asLong()).isZero();
        assertThat(viewer.http().get("/api/v1/projects?q=Secret").json().get("total").asLong()).isEqualTo(1);

        List<TestHttp.Response> strangerAttempts = List.of(
                stranger.http().get(base),
                stranger.http().get(base + "/settings"),
                stranger.http().get(base + "/members"),
                stranger.http().send("PATCH", base, Map.of("name", "x"), "If-Match", etag),
                stranger.http().put(base + "/settings", Map.of("targetScope", List.of(), "cycleLimit", 3)),
                stranger.http().post(base + "/archive", Map.of()),
                stranger.http().post(base + "/members", Map.of("userId", stranger.user().id().toString(), "role", "VIEWER")),
                stranger.http().send("PATCH", base + "/members/" + viewer.user().id(), Map.of("role", "CONTRIBUTOR")),
                stranger.http().delete(base + "/members/" + viewer.user().id(), null),
                stranger.http().post(base + "/ownership-transfers", Map.of("toUser", stranger.user().id().toString())),
                stranger.http().get("/api/v1/projects/" + UUID.randomUUID()),
                stranger.http().get("/api/v1/projects/not-a-uuid"));
        for (TestHttp.Response r : strangerAttempts) {
            assertThat(r.status()).as(r.body()).isIn(400, 404);
            assertThat(r.body()).doesNotContain("Secret Project");
        }
        assertThat(strangerAttempts.subList(0, 11)).allSatisfy(r -> assertThat(r.status()).isEqualTo(404));

        assertThat(viewer.http().get(base).status()).isEqualTo(200);
        assertThat(viewer.http().send("PATCH", base, Map.of("name", "x"), "If-Match", etag).status()).isEqualTo(403);
        assertThat(viewer.http().put(base + "/settings", Map.of("targetScope", List.of(), "cycleLimit", 3)).status()).isEqualTo(403);
        assertThat(viewer.http().post(base + "/archive", Map.of()).status()).isEqualTo(403);
        assertThat(viewer.http().post(base + "/members", Map.of("userId", stranger.user().id().toString(), "role", "VIEWER")).status())
                .isEqualTo(403);
        assertThat(owner.http().get(base).json().get("name").asString()).isEqualTo("Secret Project");
    }

    @Test
    @Tag("FR-PRJ-003")
    void administratorsSeeEveryProjectReadOnlyAndTheirReadsAreAudited() {
        Session owner = session(Role.USER);
        Session admin = session(Role.ADMIN);
        JsonNode p = createProject(owner, "Admin Visible");
        assertThat(admin.http().get("/api/v1/projects?q=Admin%20Visible").json().get("total").asLong()).isEqualTo(1);
        JsonNode seen = admin.http().get(path(p)).json();
        assertThat(seen.get("myRole").isNull()).isTrue();
        assertThat(allowed(seen)).contains("PROJECT_READ", "MEMBER_MANAGE", "PROJECT_ARCHIVE").doesNotContain("PROJECT_UPDATE");
        String etag = admin.http().get(path(p)).header("ETag");
        assertThat(admin.http().send("PATCH", path(p), Map.of("name", "hijack"), "If-Match", etag).status()).isEqualTo(404);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'ADMIN_NON_MEMBER_ACCESS' AND project_id = :p")
                .param("p", UUID.fromString(p.get("id").asString())).query(Long.class).single()).isGreaterThanOrEqualTo(2);
    }

    @Test
    @Tag("FR-PRJ-002") @Tag("BR-13")
    void ownerManagesMembersAndMembershipGrantsNoCapability() {
        Session owner = session(Role.USER);
        Session contributor = session(Role.USER);
        UserSummary inactive = newUser(accounts, Role.USER, false, false);
        jdbc.sql("UPDATE users SET status = 'DISABLED' WHERE id = :id").param("id", inactive.id()).update();
        JsonNode p = createProject(owner, "Team Project");
        String base = path(p);
        addMember(owner, p, contributor.user(), "CONTRIBUTOR");
        assertThat(owner.http().post(base + "/members", Map.of("userId", contributor.user().id().toString(), "role", "VIEWER"))
                .status()).isEqualTo(409);
        assertThat(owner.http().post(base + "/members", Map.of("userId", inactive.id().toString(), "role", "VIEWER"))
                .status()).isEqualTo(422);
        assertThat(owner.http().post(base + "/members", Map.of("userId", UUID.randomUUID().toString(), "role", "OWNER"))
                .status()).isEqualTo(422);

        moveTo(UUID.fromString(p.get("id").asString()), ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING,
                ProjectState.BASELINED, ProjectState.IN_PROGRESS);
        assertThat(allowed(contributor.http().get(base).json())).doesNotContain("CODE_WRITE", "GIT_COMMIT", "TEST_EXECUTE");
        capabilities.grant(newUser(accounts, com.aisep.identity.api.Role.ADMIN, false, false).id(), contributor.user().id(),
                Capability.DEVELOPER, null);
        assertThat(allowed(contributor.http().get(base).json())).contains("GIT_COMMIT").doesNotContain("TEST_EXECUTE");

        TestHttp.Response changed = owner.http().send("PATCH", base + "/members/" + contributor.user().id(), Map.of("role", "VIEWER"));
        assertThat(changed.json().get("role").asString()).isEqualTo("VIEWER");
        assertThat(allowed(contributor.http().get(base).json())).doesNotContain("GIT_COMMIT");
        assertThat(owner.http().delete(base + "/members/" + owner.user().id(), null).status()).isEqualTo(422);
        assertThat(owner.http().delete(base + "/members/" + contributor.user().id(), null).status()).isEqualTo(204);
        assertThat(contributor.http().get(base).status()).isEqualTo(404);
        assertThat(owner.http().get(base + "/members").json().size()).isEqualTo(1);
    }

    @Test
    @Tag("FR-PRJ-005") @Tag("BR-10")
    void ownershipTransferCompletesOnlyWhenTheRecipientAccepts() {
        Session owner = session(Role.USER);
        Session heir = session(Role.USER);
        Session other = session(Role.USER);
        JsonNode p = createProject(owner, "Handover");
        String base = path(p);
        UUID projectId = UUID.fromString(p.get("id").asString());
        assertThat(owner.http().post(base + "/ownership-transfers", Map.of("toUser", heir.user().id().toString())).status())
                .isEqualTo(422);
        addMember(owner, p, heir.user(), "CONTRIBUTOR");
        addMember(owner, p, other.user(), "CONTRIBUTOR");
        assertThat(heir.http().post(base + "/ownership-transfers", Map.of("toUser", other.user().id().toString())).status())
                .isEqualTo(403);
        JsonNode transfer = owner.http().post(base + "/ownership-transfers", Map.of("toUser", heir.user().id().toString())).json();
        String transferId = transfer.get("id").asString();
        assertThat(owner.http().get(base).json().get("pendingTransfer").get("id").asString()).isEqualTo(transferId);
        assertThat(heir.http().get("/api/v1/ownership-transfers/incoming").json().size()).isEqualTo(1);
        assertThat(other.http().post("/api/v1/ownership-transfers/" + transferId + "/accept", Map.of()).status()).isEqualTo(404);
        assertThat(owner.http().get(base).json().get("myRole").asString()).isEqualTo("OWNER");

        TestHttp.Response accepted = heir.http().post("/api/v1/ownership-transfers/" + transferId + "/accept", Map.of());
        assertThat(accepted.json().get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(heir.http().get(base).json().get("myRole").asString()).isEqualTo("OWNER");
        assertThat(owner.http().get(base).json().get("myRole").asString()).isEqualTo("CONTRIBUTOR");
        assertThat(owners(projectId)).isEqualTo(1);
        assertThat(heir.http().post("/api/v1/ownership-transfers/" + transferId + "/accept", Map.of()).status()).isEqualTo(409);

        String second = heir.http().post(base + "/ownership-transfers", Map.of("toUser", other.user().id().toString()))
                .json().get("id").asString();
        assertThat(other.http().post("/api/v1/ownership-transfers/" + second + "/decline", Map.of()).json().get("status").asString())
                .isEqualTo("DECLINED");
        assertThat(heir.http().get(base).json().get("myRole").asString()).isEqualTo("OWNER");

        JdbcClient superuser = JdbcClient.create(EmbeddedPostgresSupport.superuser(DATABASE));
        assertThatThrownBy(() -> superuser.sql("UPDATE project_members SET role = 'OWNER' WHERE project_id = :p AND user_id = :u")
                .param("p", projectId).param("u", other.user().id()).update())
                .rootCause().hasMessageContaining("ux_project_members_one_owner");
    }

    @Test
    @Tag("FR-PRJ-006") @Tag("FR-PRJ-007") @Tag("BR-14")
    void deactivatingTheOwnerFreezesTheProjectUntilAnAdminReassignsOwnership() {
        Session owner = session(Role.USER);
        Session dev = session(Role.USER);
        Session admin = session(Role.ADMIN);
        JsonNode p = createProject(owner, "Frozen Assets");
        String base = path(p);
        UUID projectId = UUID.fromString(p.get("id").asString());
        addMember(owner, p, dev.user(), "CONTRIBUTOR");
        capabilities.grant(admin.user().id(), dev.user().id(), Capability.DEVELOPER, null);
        moveTo(projectId, ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING, ProjectState.BASELINED, ProjectState.IN_PROGRESS);
        assertThat(allowed(dev.http().get(base).json())).contains("GIT_COMMIT", "DOCUMENT_UPLOAD");

        admin.http().post("/api/v1/admin/users/" + owner.user().id() + "/deactivate", Map.of());
        await().atMost(Duration.ofSeconds(10)).until(() -> "FROZEN".equals(dev.http().get(base).json().get("state").asString()));
        JsonNode frozen = dev.http().get(base).json();
        assertThat(frozen.get("previousState").asString()).isEqualTo("IN_PROGRESS");
        assertThat(allowed(frozen)).doesNotContain("GIT_COMMIT", "DOCUMENT_UPLOAD", "BUILD_RUN").contains("PROJECT_READ");
        assertThat(frozen.get("ai").get("reason").asString()).contains("frozen");

        assertThat(admin.http().post("/api/v1/admin/projects/" + projectId + "/owner",
                Map.of("newOwner", dev.user().id().toString(), "justification", "short")).status()).isEqualTo(400);
        TestHttp.Response reassigned = admin.http().post("/api/v1/admin/projects/" + projectId + "/owner",
                Map.of("newOwner", dev.user().id().toString(), "justification", "Previous owner left the company"));
        assertThat(reassigned.status()).as(reassigned.body()).isEqualTo(200);
        assertThat(reassigned.json().get("state").asString()).isEqualTo("IN_PROGRESS");
        assertThat(dev.http().get(base).json().get("myRole").asString()).isEqualTo("OWNER");
        assertThat(owners(projectId)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT target_json FROM audit_log WHERE event_type = 'OWNERSHIP_REASSIGNED' AND project_id = :p")
                .param("p", projectId).query(String.class).single()).contains("Previous owner left the company");
        assertThat(dev.http().post("/api/v1/admin/projects/" + projectId + "/owner",
                Map.of("newOwner", dev.user().id().toString(), "justification", "I want to own it")).status()).isEqualTo(403);
    }

    @Test
    @Tag("FR-PRJ-008") @Tag("FR-PRJ-009") @Tag("ERR-04")
    void autonomyModeLocksAtBaselineAndSettingsUseOptimisticLocking() {
        Session owner = session(Role.USER);
        JsonNode p = createProject(owner, "Settings Project");
        String base = path(p);
        UUID projectId = UUID.fromString(p.get("id").asString());
        String etag = owner.http().get(base).header("ETag");
        assertThat(owner.http().send("PATCH", base, Map.of("autonomyMode", "AUTONOMOUS")).status()).isEqualTo(428);
        TestHttp.Response changed = owner.http().send("PATCH", base, Map.of("autonomyMode", "AUTONOMOUS"), "If-Match", etag);
        assertThat(changed.json().get("autonomyMode").asString()).isEqualTo("AUTONOMOUS");
        assertThat(owner.http().send("PATCH", base, Map.of("name", "Stale"), "If-Match", etag).status()).isEqualTo(412);

        String settingsTag = owner.http().get(base + "/settings").header("ETag");
        TestHttp.Response settings = owner.http().send("PUT", base + "/settings", Map.of("targetScope", List.of("DEVELOPMENT", "TESTING"),
                "buildCommands", List.of("mvn -B package"), "testCommands", List.of("mvn -B test"), "cycleLimit", 3), "If-Match", settingsTag);
        assertThat(settings.status()).as(settings.body()).isEqualTo(200);
        assertThat(settings.json().get("targetScope").toString()).isEqualTo("[\"DEVELOPMENT\",\"TESTING\"]");
        String newTag = settings.header("ETag");
        assertThat(owner.http().send("PUT", base + "/settings", Map.of("targetScope", List.of("WIZARDRY"), "cycleLimit", 3),
                "If-Match", newTag).status()).isEqualTo(400);
        assertThat(owner.http().send("PUT", base + "/settings", Map.of("targetScope", List.of(), "cycleLimit", 99),
                "If-Match", newTag).status()).isEqualTo(400);

        moveTo(projectId, ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING, ProjectState.BASELINED);
        String afterBaseline = owner.http().get(base).header("ETag");
        TestHttp.Response locked = owner.http().send("PATCH", base, Map.of("autonomyMode", "APPROVAL_BASED"), "If-Match", afterBaseline);
        assertThat(locked.status()).isEqualTo(422);
        assertThat(locked.json().get("code").asString()).isEqualTo("AUTONOMY_CHANGE_NEEDS_APPROVAL");
        assertThat(owner.http().send("PATCH", base, Map.of("name", "Renamed"), "If-Match", afterBaseline).status()).isEqualTo(200);
    }

    @Test
    @Tag("FR-PRJ-011")
    void archivedProjectsAreReadOnlyAndOnlyAdministratorsRestoreOrDelete() {
        Session owner = session(Role.USER);
        Session admin = session(Role.ADMIN);
        JsonNode p = createProject(owner, "Old Project");
        String base = path(p);
        assertThat(owner.http().post(base + "/archive", Map.of()).json().get("state").asString()).isEqualTo("ARCHIVED");
        assertThat(owner.http().get("/api/v1/projects?q=Old%20Project").json().get("total").asLong()).isZero();
        assertThat(owner.http().get("/api/v1/projects?q=Old%20Project&includeArchived=true").json().get("total").asLong()).isEqualTo(1);
        String etag = owner.http().get(base).header("ETag");
        assertThat(owner.http().send("PATCH", base, Map.of("name", "x"), "If-Match", etag).status()).isEqualTo(403);
        assertThat(owner.http().post(base + "/restore", Map.of()).status()).isEqualTo(403);
        assertThat(owner.http().delete(base, null).status()).isEqualTo(403);
        // Hard delete is destructive: it needs a destructive-operation authorization (approval module, M4),
        // so it is refused until that module exists.
        assertThat(admin.http().delete(base, null).status()).isEqualTo(403);
        assertThat(admin.http().post(base + "/restore", Map.of()).json().get("state").asString()).isEqualTo("DRAFT");
        assertThat(owner.http().send("PATCH", base, Map.of("name", "Alive"), "If-Match", owner.http().get(base).header("ETag")).status())
                .isEqualTo(200);
    }

    @Test
    void memberPickerFindsActiveUsersByNameOnly() {
        Session me = session(Role.USER);
        UserSummary target = newUser(accounts, Role.USER, false, false);
        JsonNode found = me.http().get("/api/v1/users/directory?q=" + target.username().substring(0, 8)).json();
        assertThat(found.toString()).contains(target.username()).doesNotContain("@example.test");
        assertThat(me.http().get("/api/v1/users/directory?q=" + target.username() + "@example").json().size()).isZero();
        assertThat(me.http().get("/api/v1/users/directory?q=u").json().size()).isZero();
    }

    @Test
    @Tag("FR-USR-010")
    void theAdminActivityViewListsTheUsersProjects() {
        Session owner = session(Role.USER);
        createProject(owner, "Activity Probe");
        Session admin = session(Role.ADMIN);
        JsonNode activity = admin.http().get("/api/v1/admin/users/" + owner.user().id() + "/activity").json();
        List<String> keys = new ArrayList<>();
        activity.get("sections").forEach(sec -> keys.add(sec.get("key").asString()));
        assertThat(keys).contains("logins", "jobs", "projects");
        assertThat(activity.toString()).contains("Activity Probe").contains("Owner");
    }

    @Test
    @org.junit.jupiter.api.Tag("NFR-USE-02")
    void unavailableActionsComeWithTheReason() {
        Session owner = session(Role.USER);
        Session viewer = session(Role.USER);
        String id = createProject(owner, "Reasons").get("id").asString();
        assertThat(owner.http().post("/api/v1/projects/" + id + "/members",
                Map.of("userId", viewer.user().id().toString(), "role", "VIEWER")).status()).isIn(200, 201);
        JsonNode mine = viewer.http().get("/api/v1/projects/" + id).json();
        JsonNode why = mine.get("unavailableOperations");
        assertThat(mine.get("allowedOperations").toString()).doesNotContain("\"PROJECT_SETTINGS_UPDATE\"");
        assertThat(why.get("PROJECT_SETTINGS_UPDATE").asString()).contains("Owner project role").contains("yours is Viewer");
        assertThat(why.get("ARCHITECTURE_RUN").asString()).isNotBlank();
        JsonNode owned = owner.http().get("/api/v1/projects/" + id).json().get("unavailableOperations");
        assertThat(owned.has("PROJECT_SETTINGS_UPDATE")).isFalse();
        assertThat(owned.get("ARCHITECTURE_RUN").asString()).contains("Architect capability").contains("administrator grants");
        assertThat(owned.get("ANALYST_RUN").asString()).as("no opt-in yet").contains("cloud AI opt-in for requirement documents");
    }

    private long owners(UUID projectId) {
        return jdbc.sql("SELECT count(*) FROM project_members WHERE project_id = :p AND role = 'OWNER'")
                .param("p", projectId).query(Long.class).single();
    }
}
