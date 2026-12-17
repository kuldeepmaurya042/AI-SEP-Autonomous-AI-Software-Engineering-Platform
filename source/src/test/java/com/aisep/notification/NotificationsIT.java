package com.aisep.notification;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.requirements.application.ClarificationService.Coverage;
import com.aisep.requirements.application.ClarificationService.NewQuestion;
import com.aisep.requirements.domain.AnalysisLens;
import com.aisep.requirements.domain.GapCategory;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.SmtpTestServer;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * In-app and e-mail notifications end to end (FR-DSH-004): written with the change that caused them,
 * delivered to the people who can act, pushed over the event stream, read and marked read only by
 * their recipient, and e-mailed over real SMTP to a local test server when the recipient opted in.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(NotificationsIT.Jobs.class)
class NotificationsIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("notifications");
    private static final SmtpTestServer SMTP = new SmtpTestServer();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.jobs.workers-enabled", "true");
        props.put("spring.mail.host", "127.0.0.1");
        props.put("spring.mail.port", Integer.toString(SMTP.port()));
        props.put("aisep.security.public-base-url", "https://aisep.example.test");
        props.put("aisep.security.mail-from", "ai-sep@example.test");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        SMTP.close();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Jobs {
        @Bean
        JobHandler notifyProbe() {
            return new JobHandler() {
                @Override
                public String type() {
                    return "test.notify-probe";
                }

                @Override
                public JobOutcome handle(JobContext context) {
                    return context.payloadJson().contains("fail") ? JobOutcome.failed("PROBE_FAILED", "The probe was told to fail.")
                            : JobOutcome.succeeded();
                }
            };
        }
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired JobScheduler jobs;
    @Autowired ClarificationService clarification;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired JdbcClient jdbc;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private static JsonNode items(TestHttp h) {
        TestHttp.Response r = h.get("/api/v1/notifications");
        assertThat(r.status()).as(r.body()).isEqualTo(200);
        return r.json();
    }

    private static List<String> titles(TestHttp h) {
        List<String> t = new ArrayList<>();
        items(h).get("items").forEach(i -> t.add(i.get("title").asString()));
        return t;
    }

    private static JsonNode find(TestHttp h, String titleFragment) {
        for (JsonNode i : items(h).get("items")) {
            if (i.get("title").asString().contains(titleFragment)) {
                return i;
            }
        }
        return null;
    }

    private UUID project(TestHttp owner) {
        return UUID.fromString(owner.post("/api/v1/projects", Map.of("name", "Notify " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "APPROVAL_BASED", "repositoryMode", "LOCAL")).json().get("id").asString());
    }

    @Test
    @Tag("FR-DSH-004") @Tag("FR-DSH-003")
    void permissionAndOptInChangesNotifyTheirRecipientsInAppOverTheStreamAndByEmail() {
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary member = newUser(accounts, Role.USER, false, false);
        TestHttp a = login(adminUser);
        TestHttp o = login(owner);
        TestHttp m = login(member);
        UUID project = project(o);

        // Membership: the member is told, the Owner who acted is not.
        assertThat(o.post("/api/v1/projects/" + project + "/members", Map.of("userId", member.id().toString(), "role", "VIEWER"))
                .status()).isEqualTo(201);
        JsonNode added = find(m, "Added to");
        assertThat(added).isNotNull();
        assertThat(added.get("type").asString()).isEqualTo("PERMISSION_CHANGED");
        assertThat(added.get("body").asString()).contains("as viewer");
        assertThat(added.get("link").asString()).isEqualTo("/projects/" + project);
        assertThat(added.get("projectId").asString()).isEqualTo(project.toString());
        assertThat(added.get("readAt").isNull()).isTrue();
        assertThat(items(m).get("unreadCount").asLong()).isEqualTo(1);
        assertThat(m.get("/api/v1/notifications/unread-count").json().get("unreadCount").asLong()).isEqualTo(1);
        assertThat(titles(o)).noneMatch(t -> t.contains("Added to"));

        // Only the recipient reads it.
        String id = added.get("id").asString();
        assertThat(o.post("/api/v1/notifications/" + id + "/read", Map.of()).status()).isEqualTo(404);
        assertThat(m.post("/api/v1/notifications/" + id + "/read", Map.of()).json().get("unreadCount").asLong()).isZero();
        assertThat(find(m, "Added to").get("readAt").isNull()).isFalse();
        assertThat(m.get("/api/v1/notifications?unreadOnly=true").json().get("items")).isEmpty();
        assertThat(m.get("/api/v1/notifications?before=yesterday").status()).isEqualTo(400);

        // E-mail preferences: off by default, optimistic versioning, known types only.
        JsonNode prefs = m.get("/api/v1/notifications/preferences").json();
        assertThat(prefs.get("emailEnabled").asBoolean()).isFalse();
        assertThat(prefs.get("emailAvailable").asBoolean()).as("SMTP configured").isTrue();
        assertThat(prefs.get("version").asLong()).isZero();
        assertThat(prefs.get("availableTypes")).hasSize(10);
        assertThat(m.put("/api/v1/notifications/preferences", Map.of("emailEnabled", true, "types", List.of("WIZARD"), "version", 0))
                .status()).isEqualTo(400);
        assertThat(m.put("/api/v1/notifications/preferences", Map.of("types", List.of())).status()).isEqualTo(400);
        JsonNode saved = m.put("/api/v1/notifications/preferences", Map.of("emailEnabled", true, "types",
                List.of("PERMISSION_CHANGED"), "version", 0)).json();
        assertThat(saved.get("version").asLong()).isEqualTo(1);
        assertThat(saved.get("types").get(0).asString()).isEqualTo("PERMISSION_CHANGED");
        assertThat(m.put("/api/v1/notifications/preferences", Map.of("emailEnabled", false, "types", List.of(), "version", 0)).status())
                .as("stale version").isEqualTo(409);

        // A capability change: pushed to the member's open stream and e-mailed over SMTP.
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        m.stream("/api/v1/events/stream", lines::add);
        await().atMost(Duration.ofSeconds(5)).until(() -> lines.stream().anyMatch(l -> l.startsWith(":")));
        SMTP.clear();
        TestHttp.Response granted = a.put("/api/v1/admin/users/" + member.id() + "/capabilities/TESTER", Map.of("reason", "Joins QA"));
        assertThat(granted.status()).as(granted.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10)).until(() -> lines.stream().anyMatch(l -> l.contains("Capability granted: tester")));
        assertThat(lines).contains("event:notification");
        await().atMost(Duration.ofSeconds(10)).until(() -> !SMTP.messages().isEmpty());
        SmtpTestServer.Message mail = SMTP.messages().getFirst();
        assertThat(mail.to()).containsExactly(member.email());
        assertThat(mail.from()).isEqualTo("ai-sep@example.test");
        assertThat(mail.header("Subject")).isEqualTo("AI-SEP: Capability granted: tester");
        assertThat(mail.data()).contains("https://aisep.example.test/").contains("notification settings");
        await().atMost(Duration.ofSeconds(10)).until(() -> "SENT".equals(find(m, "Capability granted").get("emailStatus").asString()));
        assertThat(jdbc.sql("SELECT email_at IS NOT NULL FROM notifications WHERE user_id = :u AND title LIKE 'Capability granted%'")
                .param("u", member.id()).query(Boolean.class).single()).isTrue();

        // Opt-in: administrators are told of the request; the Owner (also the requester) of the decision, once.
        int disclosure = o.get("/api/v1/projects/" + project + "/optins").json().get("currentDisclosure").get("version").asInt();
        assertThat(o.post("/api/v1/projects/" + project + "/optins/REQ_DOCS/request", Map.of("disclosureVersion", disclosure)).status())
                .isEqualTo(201);
        JsonNode request = find(a, "Opt-in request: requirement documents");
        assertThat(request).isNotNull();
        assertThat(request.get("link").asString()).isEqualTo("/admin/governance");
        String optInId = jdbc.sql("SELECT id FROM project_optins WHERE project_id = :p AND status = 'REQUESTED'").param("p", project)
                .query(UUID.class).single().toString();
        assertThat(a.post("/api/v1/admin/optin-requests/" + optInId + "/approve", Map.of("disclosureVersion", disclosure)).status())
                .isEqualTo(200);
        assertThat(titles(o)).filteredOn(t -> t.equals("Opt-in approved: requirement documents")).hasSize(1);
        assertThat(titles(m)).as("a viewer is not told").noneMatch(t -> t.startsWith("Opt-in"));
        assertThat(SMTP.messages()).as("no e-mail for the Owner, who did not opt in").allMatch(x -> x.to().contains(member.email()));

        // Read all.
        assertThat(m.post("/api/v1/notifications/read-all", Map.of()).json().get("unreadCount").asLong()).isZero();
        assertThat(items(m).get("unreadCount").asLong()).isZero();
    }

    private static List<Coverage> fullCoverage() {
        List<Coverage> c = new ArrayList<>();
        for (GapCategory g : GapCategory.values()) {
            c.add(new Coverage(g.name(), g == GapCategory.DATABASE ? "NOT_APPLICABLE" : "COVERED",
                    g == GapCategory.DATABASE ? "No persistent data in scope" : ""));
        }
        for (AnalysisLens l : AnalysisLens.values()) {
            c.add(new Coverage(l.name(), "COVERED", ""));
        }
        return c;
    }

    @Test
    @Tag("FR-DSH-004")
    void approvalsQuestionsAndJobsNotifyThoseWhoCanAct() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary contributor = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        TestHttp o = login(owner);
        TestHttp c = login(contributor);
        TestHttp v = login(viewer);
        UUID project = project(o);
        UUID second = project(o);
        for (UUID p : List.of(project, second)) {
            o.post("/api/v1/projects/" + p + "/members", Map.of("userId", contributor.id().toString(), "role", "CONTRIBUTOR"));
            o.post("/api/v1/projects/" + p + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));
        }

        // Questions from the Analyst: everyone who may answer, including the person it worked for.
        lifecycle.transition(project, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "test");
        o.post("/api/v1/projects/" + project + "/requirements", Map.of("type", "FUNCTIONAL", "text", "Customers can pay by card.",
                "priority", "MUST", "acceptanceCriteria", "Given a customer, when they pay, then the order is paid"));
        clarification.submitQuestionnaire(owner.id(), project, UUID.randomUUID(), fullCoverage(), List.of(
                new NewQuestion(List.of("FR-001"), "PERFORMANCE", null, "How many orders per hour?", "Sizing", "Wrong sizing",
                        "MANDATORY", List.of("100", "1000"), null),
                new NewQuestion(List.of(), "MISSING", null, "Should receipts be e-mailed?", "Scope", "Missing feature", "OPTIONAL",
                        List.of("Yes", "No"), null)));
        for (TestHttp h : List.of(o, c)) {
            JsonNode q = find(h, "Questions await your answer");
            assertThat(q).isNotNull();
            assertThat(q.get("body").asString()).startsWith("2 new clarification questions in ");
            assertThat(q.get("type").asString()).isEqualTo("QUESTION_AWAITING_ANSWER");
        }
        assertThat(titles(v)).as("viewers do not answer").noneMatch(t -> t.contains("Questions"));

        // An approval request (a contributor submits the baseline for approval): only those who may decide (the Owner).
        lifecycle.transition(second, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "test");
        o.post("/api/v1/projects/" + second + "/requirements", Map.of("type", "FUNCTIONAL", "text", "Customers can order coffee.",
                "priority", "MUST", "acceptanceCriteria", "Given a customer, when they order, then the order exists"));
        TestHttp.Response draft = c.post("/api/v1/projects/" + second + "/baseline-draft", Map.of("summary", "Release 1"));
        assertThat(draft.status()).as(draft.body()).isIn(200, 201);
        JsonNode approval = find(o, "Approval requested: requirement baseline");
        assertThat(approval).isNotNull();
        assertThat(approval.get("link").asString()).isEqualTo("/projects/" + second + "/approvals");
        assertThat(titles(c)).noneMatch(t -> t.startsWith("Approval requested"));
        assertThat(titles(v)).noneMatch(t -> t.startsWith("Approval requested"));

        // Jobs: the requester hears of finished and failed top-level jobs, not of child jobs.
        UUID ok = jobs.submit(JobRequest.of("test.notify-probe", ConcurrencyClass.SYSTEM, "{}").requestedBy(contributor.id())
                .forProject(project)).id();
        UUID bad = jobs.submit(JobRequest.of("test.notify-probe", ConcurrencyClass.SYSTEM, "{\"fail\":true}")
                .requestedBy(contributor.id()).forProject(project)).id();
        jobs.submit(JobRequest.of("test.notify-probe", ConcurrencyClass.SYSTEM, "{\"fail\":true}").requestedBy(contributor.id())
                .forProject(project).withParent(ok));
        await().atMost(Duration.ofSeconds(20)).until(() -> titles(c).contains("Test notify probe finished")
                && titles(c).contains("Test notify probe failed"));
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("SELECT count(*) FROM jobs WHERE parent_job_id = :p AND finished_at"
                + " IS NOT NULL").param("p", ok).query(Long.class).single() == 1);
        assertThat(titles(c)).filteredOn(t -> t.startsWith("Test notify probe")).as("not the child").hasSize(2);
        JsonNode failed = find(c, "Test notify probe failed");
        assertThat(failed.get("type").asString()).isEqualTo("JOB_FAILED");
        assertThat(failed.get("link").asString()).isEqualTo("/projects/" + project + "/activity");
        assertThat(failed.get("emailStatus").asString()).as("not opted in").isEqualTo("NOT_REQUESTED");
        assertThat(titles(o)).noneMatch(t -> t.startsWith("Test notify probe"));
        assertThat(jdbc.sql("SELECT count(*) FROM notifications n JOIN audit_log a ON a.seq = n.audit_seq WHERE a.event_type = 'JOB_FINISHED'"
                + " AND n.user_id = :u").param("u", contributor.id()).query(Long.class).single()).isEqualTo(2);
        assertThat(bad).isNotNull();
    }
}
