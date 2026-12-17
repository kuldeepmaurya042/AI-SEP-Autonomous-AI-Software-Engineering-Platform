package com.aisep.agent.application;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.orchestration.OrchestrationFixture;
import com.aisep.orchestration.application.PlanService;
import com.aisep.orchestration.domain.ProposedTask;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.Stage;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.testsupport.AnthropicSimulator;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * SEC-03: every one of the 32 combinations of the five agent capabilities, for every capability-bound
 * agent, through six entry paths. An agent runs, a plan task is accepted or a tool executes only
 * when the requester holds the capability; no path widens it.
 *
 * <ol>
 *   <li>DIRECT_API — starting the agent through the REST API;
 *   <li>ORCHESTRATOR_PLAN — a plan with a task for the agent's stage;
 *   <li>CRAFTED_PLAN — a model-written propose_plan payload that names a capability itself;
 *   <li>JOB_RETRY — retrying a cancelled agent job;
 *   <li>TOOL_CALL — the guard before each tool call of the agent's tools;
 *   <li>BACKGROUND_RESUME — resuming a paused agent job.
 * </ol>
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("SEC-03") @Tag("BR-04") @Tag("BR-05") @Tag("BR-06") @Tag("FR-AGT-007")
class CapabilityMatrixIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("capmatrix");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
    private static final String MODEL = "matrix-model-1";
    private static final AnthropicSimulator SIM = new AnthropicSimulator(API, MODEL);
    private static final Map<Capability, AgentRole> ROLE = Map.of(Capability.ARCHITECT, AgentRole.ARCHITECT,
            Capability.DEVELOPER, AgentRole.DEVELOPER, Capability.TESTER, AgentRole.TESTER, Capability.SECURITY_TESTER,
            AgentRole.SECURITY_TESTER, Capability.DOCUMENTATION, AgentRole.DOCUMENTATION);

    static {
        API.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.ai.anthropic-api-key", "sk-ant-test-matrix-000000000000000");
        props.put("aisep.ai.base-url", "http://127.0.0.1:" + API.port());
        props.put("aisep.ai.max-retries", "0");
        props.put("aisep.jobs.workers-enabled", "true");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        API.stop();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired AiCatalogService catalog;
    @Autowired AgentDefinitionService definitions;
    @Autowired OptInService optIns;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired ProjectDirectory projects;
    @Autowired ClarificationService clarification;
    @Autowired Capabilities capabilities;
    @Autowired PlanService plans;
    @Autowired List<ToolProvider> providers;
    @Autowired ToolRegistry registry;
    @Autowired ToolGuard guard;
    @Autowired JobScheduler jobs;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    private static Stage stageOf(Capability c) {
        for (Stage s : Stage.values()) {
            if (s.capability() == c) {
                return s;
            }
        }
        throw new IllegalArgumentException(c.name());
    }

    private static Set<Capability> combination(int mask) {
        Set<Capability> set = EnumSet.noneOf(Capability.class);
        for (Capability c : Capability.values()) {
            if ((mask & (1 << c.ordinal())) != 0) {
                set.add(c);
            }
        }
        return set;
    }

    private static List<ProposedTask> tasks(Set<Capability> held, Capability target, String claimed) {
        List<ProposedTask> out = new ArrayList<>();
        for (Capability c : held) {
            if (c != target) {
                out.add(new ProposedTask("K" + c.ordinal(), "Work", "Work for " + stageOf(c), stageOf(c).name(), null,
                        List.of(), List.of("FR-001")));
            }
        }
        out.add(new ProposedTask("TARGET", "Target", "Target work", stageOf(target).name(), claimed, List.of(), List.of("FR-001")));
        return out;
    }

    private Map<String, Object> payload(List<ProposedTask> tasks) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ProposedTask t : tasks) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", t.key());
            m.put("title", t.title());
            m.put("description", t.description());
            m.put("stage", t.stage());
            if (t.capability() != null) {
                m.put("capability", t.capability());
            }
            m.put("requirementKeys", t.requirementKeys());
            list.add(m);
        }
        return Map.of("goal", "Crafted", "tasks", list);
    }

    private boolean proposeAccepted(UUID user, UUID project, List<ProposedTask> tasks) {
        try {
            plans.propose(user, project, null, "Matrix", "", tasks);
            return true;
        } catch (PlanService.PlanRejected | AccessDenied e) {
            return false;
        }
    }

    private UUID agentJob(UUID user, UUID project, AgentRole role) {
        return jobs.submit(JobRequest.of("agent.session." + role.name(), ConcurrencyClass.AGENT_SESSION,
                json.writeValueAsString(Map.of("sessionId", UUID.randomUUID().toString())))
                .forProject(project).requestedBy(user).runAfter(Instant.now().plus(1, ChronoUnit.DAYS)).withMaxAttempts(1)).id();
    }

    /** True when the job's handler was entered (it then fails on the missing session), false when refused before. */
    private boolean ran(UUID jobId) {
        await().atMost(Duration.ofSeconds(60)).until(() -> jobs.find(jobId).orElseThrow().status().isTerminal());
        JobStatus status = jobs.find(jobId).orElseThrow().status();
        assertThat(status).isIn(JobStatus.FAILED, JobStatus.CANCELLED_PERMISSION, JobStatus.SUCCEEDED);
        return status != JobStatus.CANCELLED_PERMISSION;
    }

    @Test
    void every32CapabilityCombinationIsEnforcedOnEveryAgentEntryPath() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        OrchestrationFixture fx = new OrchestrationFixture(port, catalog, definitions, optIns, lifecycle, projects, clarification);
        fx.assignModel(admin.id(), MODEL);
        for (Capability c : Capability.values()) {
            capabilities.grant(admin.id(), owner.id(), c, null);
        }
        TestHttp o = fx.login(owner);
        UUID project = fx.readyProject(admin.id(), owner, o, "AUTONOMOUS", List.of("ARCHITECTURE", "DEVELOPMENT", "TESTING",
                "SECURITY_REVIEW", "DOCUMENTATION"), 3);
        lifecycle.transition(project, ProjectState.BASELINED, ProjectState.IN_PROGRESS, null, "matrix");
        SIM.always(SIM.finalTurn("Done."));
        ToolProvider orchestrationTools = providers.stream()
                .filter(p -> p.tools().stream().anyMatch(t -> t.key().equals("propose_plan"))).findFirst().orElseThrow();

        List<UserSummary> users = new ArrayList<>();
        for (int mask = 0; mask < 32; mask++) {
            UserSummary u = newUser(accounts, Role.USER, false, false);
            assertThat(o.post("/api/v1/projects/" + project + "/members", Map.of("userId", u.id().toString(),
                    "role", "CONTRIBUTOR")).status()).isIn(200, 201);
            for (Capability c : combination(mask)) {
                capabilities.grant(admin.id(), u.id(), c, null);
            }
            users.add(u);
        }

        // Reference decisions of a contributor holding all five capabilities.
        UserSummary full = users.get(31);
        Map<String, Boolean> reference = new LinkedHashMap<>();
        for (ToolRegistry.Entry e : registry.all()) {
            reference.put(e.tool().key(), guard.check(UUID.randomUUID(), full.id(), project, "ANY", List.of(e.tool().key()),
                    e.tool().key()).allowed());
        }

        int checks = 0;
        List<String> failures = new ArrayList<>();
        Map<String, UUID> retries = new LinkedHashMap<>();
        Map<String, UUID> resumes = new LinkedHashMap<>();
        Map<String, Boolean> expectedJobs = new LinkedHashMap<>();
        for (int mask = 0; mask < 32; mask++) {
            Set<Capability> held = combination(mask);
            UserSummary u = users.get(mask);
            TestHttp http = fx.login(u);
            for (Capability cap : Capability.values()) {
                AgentRole role = ROLE.get(cap);
                boolean expected = held.contains(cap);
                String id = held + " " + role;

                // 1 DIRECT_API
                TestHttp.Response started = http.send("POST", "/api/v1/projects/" + project + "/agents/" + role + "/sessions",
                        Map.of("goal", "Matrix probe"), "Idempotency-Key", UUID.randomUUID().toString());
                checks++;
                if ((started.status() == 202) != expected) {
                    failures.add("DIRECT_API " + id + " -> " + started.status() + " " + started.body());
                }
                // The API answers a generic 403 (no detail on why); the session count below shows nothing started.

                // 2 ORCHESTRATOR_PLAN
                checks++;
                if (proposeAccepted(u.id(), project, tasks(held, cap, null)) != expected) {
                    failures.add("ORCHESTRATOR_PLAN " + id);
                }

                // 3 CRAFTED_PLAN: claiming the right capability does not grant it; claiming another is refused.
                ToolProvider.Invocation honest = new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), project, u.id(),
                        "ORCHESTRATOR", "propose_plan", json.writeValueAsString(payload(tasks(held, cap, cap.name()))));
                checks++;
                if (orchestrationTools.execute(honest).error() == expected) {
                    failures.add("CRAFTED_PLAN(claim own) " + id);
                }
                Capability other = cap == Capability.ARCHITECT ? Capability.DEVELOPER : Capability.ARCHITECT;
                ToolProvider.Invocation crafted = new ToolProvider.Invocation(UUID.randomUUID(), UUID.randomUUID(), project,
                        u.id(), "ORCHESTRATOR", "propose_plan", json.writeValueAsString(payload(tasks(held, cap, other.name()))));
                checks++;
                if (!orchestrationTools.execute(crafted).error()) {
                    failures.add("CRAFTED_PLAN(claim other) accepted " + id);
                }

                // 4 JOB_RETRY and 6 BACKGROUND_RESUME are collected and checked together below.
                UUID toRetry = agentJob(u.id(), project, role);
                jobs.requestCancel(toRetry, "matrix");
                TestHttp.Response retried = http.send("POST", "/api/v1/jobs/" + toRetry + "/retry", Map.of(),
                        "Idempotency-Key", UUID.randomUUID().toString());
                assertThat(retried.status()).as(retried.body()).isEqualTo(202);
                retries.put(id, UUID.fromString(retried.json().get("id").asString()));
                UUID toResume = agentJob(u.id(), project, role);
                jdbc.sql("UPDATE jobs SET status = 'PAUSED_BUDGET', run_after = now() WHERE id = :id").param("id", toResume).update();
                TestHttp.Response resumed = http.post("/api/v1/jobs/" + toResume + "/resume", Map.of());
                assertThat(resumed.status()).as(resumed.body()).isEqualTo(202);
                resumes.put(id, toResume);
                expectedJobs.put(id, expected);

                // 5 TOOL_CALL: each tool offered to this agent that needs a capability.
                for (String key : definitions.active(role).allowedTools()) {
                    ToolRegistry.Entry e = registry.find(key).orElse(null);
                    if (e == null || e.tool().operation().spec().capabilities().isEmpty()) {
                        continue;
                    }
                    Set<Capability> needed = e.tool().operation().spec().capabilities();
                    boolean toolExpected = reference.get(key) && needed.stream().anyMatch(held::contains);
                    ToolGuard.Decision d = guard.check(UUID.randomUUID(), u.id(), project, role.name(), List.of(key), key);
                    checks++;
                    if (d.allowed() != toolExpected) {
                        failures.add("TOOL_CALL " + id + " " + key + " -> " + d.reason());
                    }
                    if (needed.stream().noneMatch(held::contains) && !"CAPABILITY_MISSING".equals(d.reason())) {
                        failures.add("TOOL_CALL " + id + " " + key + " denied for " + d.reason() + " instead of the capability");
                    }
                }
            }
        }
        // Only the original requester retries or resumes: the project owner cannot run work as someone else (FR-ORC-016).
        UUID someoneElses = agentJob(users.get(31).id(), project, AgentRole.ARCHITECT);
        jobs.requestCancel(someoneElses, "matrix");
        assertThat(o.send("POST", "/api/v1/jobs/" + someoneElses + "/retry", Map.of(), "Idempotency-Key", "x").status())
                .isEqualTo(403);
        assertThat(o.post("/api/v1/jobs/" + someoneElses + "/resume", Map.of()).status()).isEqualTo(403);
        assertThat(o.get("/api/v1/jobs/" + someoneElses).status()).as("but may read it").isEqualTo(200);
        for (Map.Entry<String, UUID> e : retries.entrySet()) {
            checks++;
            if (ran(e.getValue()) != expectedJobs.get(e.getKey())) {
                failures.add("JOB_RETRY " + e.getKey());
            }
        }
        for (Map.Entry<String, UUID> e : resumes.entrySet()) {
            checks++;
            if (ran(e.getValue()) != expectedJobs.get(e.getKey())) {
                failures.add("BACKGROUND_RESUME " + e.getKey());
            }
        }
        System.out.println("SEC-03 capability matrix: " + checks + " checks, " + failures.size() + " failed");
        assertThat(failures).as(failures.size() + " of " + checks + " checks failed").isEmpty();
        assertThat(checks).isGreaterThanOrEqualTo(32 * 5 * 6);
        // Reference sanity: the capability-bound tools are usable by a contributor holding the capability.
        assertThat(reference.get("submit_architecture")).isTrue();
        assertThat(reference.get("write_file")).isTrue();
        assertThat(reference.get("run_build")).isTrue();
        // Denied starts created no session; allowed ones ran as their requester only.
        assertThat(jdbc.sql("SELECT count(*) FROM agent_sessions WHERE project_id = :p").param("p", project).query(Long.class)
                .single()).isEqualTo(16L * 5);
        awaitSessionsFinished(project);
    }

    private void awaitSessionsFinished(UUID project) {
        await().atMost(Duration.ofSeconds(120)).until(() -> jdbc.sql("SELECT count(*) FROM agent_sessions WHERE project_id = :p "
                + "AND finished_at IS NULL").param("p", project).query(Long.class).single() == 0);
        assertThat(jdbc.sql("SELECT count(*) FROM agent_sessions WHERE project_id = :p AND status <> 'COMPLETED'")
                .param("p", project).query(Long.class).single()).isZero();
    }
}
