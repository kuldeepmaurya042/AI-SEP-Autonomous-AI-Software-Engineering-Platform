package com.aisep.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.notification.domain.NotificationRules.Draft;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Which audit records notify whom (FR-DSH-004, FR-DOC-005, FR-AIU-005; D-190). */
class NotificationRulesTest {

    static final UUID P = UUID.randomUUID();
    static final UUID OWNER = UUID.randomUUID();
    static final UUID CONTRIB = UUID.randomUUID();
    static final UUID ADMIN = UUID.randomUUID();
    static final UUID ACTOR = UUID.randomUUID();
    static final UUID JOB = UUID.randomUUID();

    final Map<UUID, NotificationRules.Job> jobs = new HashMap<>();

    final NotificationRules.Directory dir = new NotificationRules.Directory() {
        @Override
        public Optional<String> projectLabel(UUID projectId) {
            return projectId.equals(P) ? Optional.of("SHOP Coffee shop") : Optional.empty();
        }

        @Override
        public List<UUID> allowed(UUID projectId, Operation operation) {
            return switch (operation) {
                case CLARIFICATION_ANSWER -> List.of(OWNER, CONTRIB, ACTOR);
                case CHECKPOINT_DECIDE -> List.of(OWNER);
                default -> List.of();
            };
        }

        @Override
        public List<UUID> owners(UUID projectId) {
            return List.of(OWNER);
        }

        @Override
        public List<UUID> admins() {
            return List.of(ADMIN);
        }

        @Override
        public Optional<NotificationRules.Job> job(UUID jobId) {
            return Optional.ofNullable(jobs.get(jobId));
        }
    };

    static AuditEvent user(String type, UUID project, Map<String, Object> target) {
        return AuditEvent.byUser(ACTOR, type, project, target, AuditEvent.Outcome.SUCCESS);
    }

    static AuditEvent system(String type, UUID project, Map<String, Object> target) {
        return AuditEvent.bySystem(type, project, target, AuditEvent.Outcome.SUCCESS);
    }

    List<Draft> drafts(AuditEvent e) {
        return NotificationRules.drafts(e, dir);
    }

    @Test
    @Tag("FR-DSH-004")
    void questionsGoToEveryoneWhoMayAnswerButTheActor() {
        List<Draft> d = drafts(user("CLARIFICATION_ROUND_CREATED", P, Map.of("questions", 3)));
        assertThat(d).extracting(Draft::recipient).containsExactly(OWNER, CONTRIB);
        assertThat(d.get(0).type()).isEqualTo(NotificationType.QUESTION_AWAITING_ANSWER);
        assertThat(d.get(0).body()).isEqualTo("3 new clarification questions in SHOP Coffee shop.");
        assertThat(d.get(0).link()).isEqualTo("/projects/" + P + "/clarifications");
        assertThat(drafts(user("CLARIFICATION_ROUND_CREATED", P, Map.of("questions", 2, "agentSessionId", UUID.randomUUID().toString()))))
                .as("asked by the Analyst for the actor").extracting(Draft::recipient).containsExactly(OWNER, CONTRIB, ACTOR);
        assertThat(drafts(user("CLARIFICATION_ROUND_CREATED", P, Map.of("questions", 0)))).isEmpty();
        assertThat(drafts(user("CLARIFICATION_ROUND_CREATED", P, Map.of("questions", "1"))).get(0).body()).contains("1 new clarification question in");
    }

    @Test
    @Tag("FR-DSH-004")
    void approvalsGoToThoseWhoMayDecide() {
        List<Draft> d = drafts(system("APPROVAL_REQUESTED", P, Map.of("checkpoint", "FINAL_RELEASE")));
        assertThat(d).singleElement().satisfies(x -> {
            assertThat(x.recipient()).isEqualTo(OWNER);
            assertThat(x.type()).isEqualTo(NotificationType.APPROVAL_PENDING);
            assertThat(x.title()).isEqualTo("Approval requested: final release");
            assertThat(x.link()).endsWith("/approvals");
        });
    }

    @Test
    @Tag("FR-DSH-004")
    void jobsNotifyTheirRequesterForTopLevelOutcomes() {
        jobs.put(JOB, new NotificationRules.Job(CONTRIB, null, "execution.build", null));
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "SUCCEEDED")))).singleElement()
                .satisfies(x -> {
                    assertThat(x.recipient()).isEqualTo(CONTRIB);
                    assertThat(x.type()).isEqualTo(NotificationType.JOB_SUCCEEDED);
                    assertThat(x.title()).isEqualTo("Execution build finished");
                    assertThat(x.body()).isEqualTo("Execution build in SHOP Coffee shop finished.");
                });
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "FAILED"))).get(0).type())
                .isEqualTo(NotificationType.JOB_FAILED);
        jobs.put(JOB, new NotificationRules.Job(CONTRIB, null, "agent.session", "Monthly budget reached"));
        Draft paused = drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "PAUSED_BUDGET"))).get(0);
        assertThat(paused.type()).isEqualTo(NotificationType.JOB_PAUSED);
        assertThat(paused.body()).contains("paused (budget)").contains("Monthly budget reached");
        Draft permission = drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "CANCELLED_PERMISSION"))).get(0);
        assertThat(permission.title()).endsWith("stopped");
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "CANCELLED")))).as("own cancel").isEmpty();
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "PAUSED_CHILD")))).isEmpty();
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "RETRY_SCHEDULED")))).isEmpty();
        jobs.put(JOB, new NotificationRules.Job(CONTRIB, UUID.randomUUID(), "agent.session", null));
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "FAILED")))).as("child job").isEmpty();
        jobs.put(JOB, new NotificationRules.Job(null, null, "release.prepare", null));
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", JOB.toString(), "status", "FAILED")))).as("system job").isEmpty();
        assertThat(drafts(system("JOB_FINISHED", P, Map.of("jobId", UUID.randomUUID().toString(), "status", "FAILED")))).isEmpty();
    }

    @Test
    @Tag("FR-DSH-004")
    void permissionChangesGoToTheAffectedUser() {
        Draft granted = drafts(user("CAPABILITY_GRANTED", null, Map.of("userId", CONTRIB.toString(), "capability", "SECURITY_TESTER")))
                .get(0);
        assertThat(granted.recipient()).isEqualTo(CONTRIB);
        assertThat(granted.type()).isEqualTo(NotificationType.PERMISSION_CHANGED);
        assertThat(granted.title()).isEqualTo("Capability granted: security tester");
        assertThat(drafts(user("CAPABILITY_REVOKED", null, Map.of("userId", CONTRIB.toString(), "capability", "TESTER"))).get(0).body())
                .contains("revoked");
        assertThat(drafts(user("MEMBER_ADDED", P, Map.of("userId", CONTRIB.toString(), "role", "VIEWER"))).get(0).body())
                .isEqualTo("You were added to SHOP Coffee shop as viewer.");
        assertThat(drafts(user("MEMBER_ROLE_CHANGED", P, Map.of("userId", CONTRIB.toString(), "old", "VIEWER", "new",
                "CONTRIBUTOR"))).get(0).body()).contains("from viewer to contributor");
        assertThat(drafts(user("MEMBER_REMOVED", P, Map.of("userId", CONTRIB.toString(), "role", "VIEWER"))).get(0).link())
                .isEqualTo("/projects");
        assertThat(drafts(user("MEMBER_ADDED", P, Map.of("userId", ACTOR.toString(), "role", "VIEWER")))).as("own action").isEmpty();
        assertThat(drafts(user("USER_MFA_RESET", null, Map.of("userId", CONTRIB.toString()))).get(0).type())
                .isEqualTo(NotificationType.SECURITY_ALERT);
    }

    @Test
    @Tag("FR-DSH-004") @Tag("FR-AIG-002")
    void optInsGoToAdministratorsThenToOwnersAndTheRequester() {
        assertThat(drafts(user("OPTIN_REQUESTED", P, Map.of("scope", "SOURCE_CODE")))).singleElement().satisfies(x -> {
            assertThat(x.recipient()).isEqualTo(ADMIN);
            assertThat(x.title()).isEqualTo("Opt-in request: source code");
            assertThat(x.link()).isEqualTo("/admin/governance");
        });
        List<Draft> approved = drafts(user("OPTIN_APPROVED", P, Map.of("scope", "REQ_DOCS", "requestedBy", CONTRIB.toString())));
        assertThat(approved).extracting(Draft::recipient).containsExactly(OWNER, CONTRIB);
        assertThat(approved.get(0).body()).isEqualTo("The opt-in for requirement documents in SHOP Coffee shop was approved.");
        assertThat(drafts(user("OPTIN_REVOKED", P, Map.of("scope", "REQ_DOCS", "requestedBy", OWNER.toString()))))
                .extracting(Draft::title).containsExactly("Opt-in revoked: requirement documents");
    }

    @Test
    @Tag("FR-DOC-005")
    void infectedUploadsAlertAdministratorsAndTheUploader() {
        AuditEvent e = AuditEvent.byUser(ACTOR, "DOCUMENT_INFECTED", P, Map.of("filename", "spec.docx", "signature", "Eicar-Signature"),
                AuditEvent.Outcome.DENIED);
        List<Draft> d = drafts(e);
        assertThat(d).extracting(Draft::recipient).containsExactly(ADMIN, ACTOR);
        assertThat(d.get(0).body()).isEqualTo("An upload spec.docx to SHOP Coffee shop matched Eicar-Signature and was quarantined.");
        assertThat(d.get(1).body()).startsWith("Your upload spec.docx");
        assertThat(d).allMatch(x -> x.type() == NotificationType.SECURITY_ALERT);
    }

    @Test
    @Tag("FR-AIU-005")
    void budgetThresholdsGoToAdministratorsAndTheBudgetHolder() {
        Map<String, Object> project = Map.of("scope", "PROJECT", "subjectId", P.toString(), "period", "2026-11", "level", 80, "spent",
                "80.00", "limit", "100.00");
        List<Draft> warning = drafts(system("AI_BUDGET_WARNING", P, project));
        assertThat(warning).extracting(Draft::recipient).containsExactly(ADMIN, OWNER);
        assertThat(warning.get(0).body()).isEqualTo("The AI budget of SHOP Coffee shop reached 80% for 2026-11: 80.00 of 100.00 USD.");
        assertThat(warning.get(0).link()).isEqualTo("/admin/ai");
        assertThat(warning.get(1).link()).endsWith("/cloud-ai");
        Map<String, Object> personal = Map.of("scope", "USER", "subjectId", CONTRIB.toString(), "period", "2026-11", "level", 100,
                "spent", "10.00", "limit", "10.00");
        List<Draft> reached = drafts(system("AI_BUDGET_REACHED", null, personal));
        assertThat(reached).extracting(Draft::recipient).containsExactly(ADMIN, CONTRIB);
        assertThat(reached.get(1).body()).contains("is used up").contains("New AI calls are refused.");
    }

    @Test
    void otherAndDeniedRecordsNotifyNobody() {
        assertThat(drafts(user("PROJECT_CREATED", P, Map.of()))).isEmpty();
        assertThat(drafts(AuditEvent.byUser(ACTOR, "APPROVAL_REQUESTED", P, Map.of(), AuditEvent.Outcome.DENIED))).isEmpty();
        assertThat(drafts(user("CAPABILITY_GRANTED", null, Map.of("userId", "not-a-uuid", "capability", "TESTER")))).isEmpty();
        assertThat(NotificationRules.jobLabel("release.prepare")).isEqualTo("Release prepare");
        assertThat(NotificationRules.jobLabel("")).isEqualTo("Job");
    }
}
