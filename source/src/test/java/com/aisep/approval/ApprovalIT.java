package com.aisep.approval;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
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
@Import(TestArtifacts.class)
class ApprovalIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("approval");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Approvals approvals;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired Capabilities capabilities;
    @Autowired JdbcClient jdbc;

    private record Session(UserSummary user, TestHttp http) {}

    private Session session(Role role) {
        UserSummary user = newUser(accounts, role, false, false);
        TestHttp http = new TestHttp(port);
        assertThat(http.login(user.username(), PASSWORD).status()).isEqualTo(200);
        return new Session(user, http);
    }

    private UUID project(Session owner, String mode) {
        TestHttp.Response r = owner.http().post("/api/v1/projects",
                Map.of("name", "Approval " + UUID.randomUUID().toString().substring(0, 6), "autonomyMode", mode, "repositoryMode", "LOCAL"));
        assertThat(r.status()).as(r.body()).isEqualTo(201);
        return UUID.fromString(r.json().get("id").asString());
    }

    private void member(Session owner, UUID project, UserSummary user, String role) {
        assertThat(owner.http().post("/api/v1/projects/" + project + "/members", Map.of("userId", user.id().toString(), "role", role))
                .status()).isEqualTo(201);
    }

    private ApprovalView pendingBaseline(UUID project, String content) {
        lifecycle.transition(project, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "test");
        lifecycle.transition(project, ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING, null, "test");
        TestArtifacts.put(project, "baseline-1", content);
        return approvals.request(project, Checkpoint.REQUIREMENT_BASELINE, TestArtifacts.TYPE, "baseline-1",
                TestArtifacts.hash(content), "Baseline v1", null);
    }

    private TestHttp.Response decide(Session who, ApprovalView a, String decision, String comment) {
        return who.http().post("/api/v1/approvals/" + a.id() + "/decision",
                comment == null ? Map.of("decision", decision) : Map.of("decision", decision, "comment", comment));
    }

    @Test
    @Tag("FR-APR-001") @Tag("FR-APR-002") @Tag("FR-APR-003") @Tag("FR-APR-004")
    void checkpointsApplyByModeAndAdminPolicyAndTheBaselineIsAlwaysRequired() {
        Session owner = session(Role.USER);
        Session admin = session(Role.ADMIN);
        UUID approvalBased = project(owner, "APPROVAL_BASED");
        UUID autonomous = project(owner, "AUTONOMOUS");
        for (Checkpoint c : Checkpoint.values()) {
            assertThat(approvals.required(approvalBased, c)).as(c.name()).isTrue();
            // A submitted deliverable document is always decided by the Owner (FR-DGN-011, D-178).
            assertThat(approvals.required(autonomous, c)).as(c.name())
                    .isEqualTo(c == Checkpoint.REQUIREMENT_BASELINE || !c.workflow());
        }
        assertThat(admin.http().put("/api/v1/admin/approval-policies/DOCUMENT_DELIVERABLE", Map.of("mandatoryAllModes", false))
                .status()).isEqualTo(400);
        assertThat(admin.http().put("/api/v1/admin/approval-policies/ARCHITECTURE", Map.of("mandatoryAllModes", true)).status())
                .isEqualTo(200);
        try {
            assertThat(approvals.required(autonomous, Checkpoint.ARCHITECTURE)).isTrue();
            JsonNode overview = owner.http().get("/api/v1/projects/" + autonomous + "/approvals").json();
            assertThat(overview.get("checkpoints").size()).isEqualTo(6);
            assertThat(admin.http().put("/api/v1/admin/approval-policies/REQUIREMENT_BASELINE", Map.of("mandatoryAllModes", false))
                    .status()).isEqualTo(422);
            assertThat(owner.http().put("/api/v1/admin/approval-policies/ARCHITECTURE", Map.of("mandatoryAllModes", false))
                    .status()).isEqualTo(403);
        } finally {
            admin.http().put("/api/v1/admin/approval-policies/ARCHITECTURE", Map.of("mandatoryAllModes", false));
        }
        assertThat(approvals.required(autonomous, Checkpoint.ARCHITECTURE)).isFalse();
    }

    @Test
    @Tag("FR-APR-005") @Tag("FR-APR-006") @Tag("FR-APR-007") @Tag("FR-USR-010")
    void anApprovalHoldsOnlyForTheExactArtifactVersionDecided() {
        Session owner = session(Role.USER);
        UUID project = project(owner, "APPROVAL_BASED");
        ApprovalView pending = pendingBaseline(project, "REQ-1 The system shall...");
        assertThat(decide(owner, pending, "REJECTED", null).status()).isEqualTo(400);
        TestHttp.Response approved = decide(owner, pending, "APPROVED", "Looks complete");
        assertThat(approved.status()).as(approved.body()).isEqualTo(200);
        JsonNode body = approved.json();
        assertThat(body.get("decision").asString()).isEqualTo("APPROVED");
        assertThat(body.get("decisionType").asString()).isEqualTo("OWNER");
        assertThat(body.get("deciderRole").asString()).isEqualTo("OWNER");
        assertThat(body.get("decidedBy").asString()).isEqualTo(owner.user().id().toString());
        assertThat(body.get("artifactHash").asString()).isEqualTo(TestArtifacts.hash("REQ-1 The system shall..."));
        assertThat(approvals.isApproved(project, Checkpoint.REQUIREMENT_BASELINE, TestArtifacts.TYPE, "baseline-1",
                TestArtifacts.hash("REQ-1 The system shall..."))).isTrue();
        assertThat(approvals.isApproved(project, Checkpoint.REQUIREMENT_BASELINE, TestArtifacts.TYPE, "baseline-1",
                TestArtifacts.hash("REQ-1 The system shall... (edited)"))).isFalse();
        assertThat(decide(owner, pending, "APPROVED", null).status()).isEqualTo(409);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'APPROVAL_DECIDED' AND project_id = :p")
                .param("p", project).query(Long.class).single()).isEqualTo(1);
        // FR-USR-010: the decision appears in the administrator's view of the user's activity.
        JsonNode activity = session(Role.ADMIN).http().get("/api/v1/admin/users/" + owner.user().id() + "/activity").json();
        JsonNode decisions = null;
        for (JsonNode section : activity.get("sections")) {
            if (section.get("key").asString().equals("approvals")) {
                decisions = section.get("items");
            }
        }
        assertThat(decisions).as(activity.toString()).isNotNull();
        assertThat(decisions.toString()).contains("APPROVED");
    }

    @Test
    @Tag("FR-APR-007")
    void aDecisionOnAnArtifactThatChangedMeanwhileIsRefusedAndTheRequestSuperseded() {
        Session owner = session(Role.USER);
        UUID project = project(owner, "APPROVAL_BASED");
        ApprovalView pending = pendingBaseline(project, "version one");
        TestArtifacts.put(project, "baseline-1", "version two");
        TestHttp.Response refused = decide(owner, pending, "APPROVED", null);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo("ARTIFACT_CHANGED");
        assertThat(jdbc.sql("SELECT decision FROM approvals WHERE id = :id").param("id", pending.id()).query(String.class).single())
                .isEqualTo("SUPERSEDED");
    }

    @Test
    @Tag("BR-11") @Tag("BR-12") @Tag("FR-APR-008")
    void onlyTheOwnerDecidesAndAdministratorsOverrideWithAJustification() {
        Session owner = session(Role.USER);
        Session contributor = session(Role.USER);
        Session viewer = session(Role.USER);
        Session admin = session(Role.ADMIN);
        Session outsider = session(Role.USER);
        UUID project = project(owner, "APPROVAL_BASED");
        member(owner, project, contributor.user(), "CONTRIBUTOR");
        member(owner, project, viewer.user(), "VIEWER");
        for (Capability c : Capability.values()) {
            capabilities.grant(admin.user().id(), contributor.user().id(), c, null);
        }
        ApprovalView pending = pendingBaseline(project, "baseline text");
        assertThat(decide(contributor, pending, "APPROVED", "ok").status()).as("all capabilities, still not Owner").isEqualTo(403);
        assertThat(decide(viewer, pending, "APPROVED", "ok").status()).isEqualTo(403);
        assertThat(decide(outsider, pending, "APPROVED", "ok").status()).as("non-member: hidden").isEqualTo(404);
        TestHttp.Response noJustification = decide(admin, pending, "APPROVED", null);
        assertThat(noJustification.status()).isEqualTo(400);
        assertThat(noJustification.json().get("code").asString()).isEqualTo("COMMENT_REQUIRED");
        TestHttp.Response override = decide(admin, pending, "APPROVED", "Owner on leave; release deadline");
        assertThat(override.status()).as(override.body()).isEqualTo(200);
        assertThat(override.json().get("decisionType").asString()).isEqualTo("ADMIN_OVERRIDE");
        assertThat(override.json().get("deciderRole").asString()).isEqualTo("ADMIN");
        assertThat(override.json().get("comment").asString()).contains("Owner on leave");
    }

    @Test
    @Tag("BR-12")
    void theOwnerNeedsNoStageCapabilityToApprove() {
        Session owner = session(Role.USER);
        UUID project = project(owner, "APPROVAL_BASED");
        assertThat(capabilities.grantsOf(owner.user().id())).isEmpty();
        ApprovalView pending = pendingBaseline(project, "x");
        assertThat(decide(owner, pending, "CHANGES_REQUESTED", "Add the performance requirements").status()).isEqualTo(200);
    }
}
