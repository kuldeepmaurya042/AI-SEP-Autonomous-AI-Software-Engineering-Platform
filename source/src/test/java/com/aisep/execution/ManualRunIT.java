package com.aisep.execution;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.execution.application.ImageRegistry;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Manual build and test runs through the API, a job and a real sandbox, with hashed evidence
 * (FR-EXE-011, FR-EXE-014). The workspace is the project's working copy from source control (M10).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class ManualRunIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("manualrun");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.jobs.workers-enabled", "true");
        // One build at a time, so a build can be held in the queue behind another (ERR-13 test).
        props.put("aisep.limits.builds", "1");
        TestProperties.register(registry, props);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Capabilities capabilities;
    @Autowired ImageRegistry images;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired JobScheduler jobs;
    @Autowired ArtifactStore artifacts;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private UUID baselinedProject(TestHttp owner, List<String> build, List<String> test) {
        JsonNode p = owner.post("/api/v1/projects", Map.of("name", "Runs " + UUID.randomUUID().toString().substring(0, 5),
                "autonomyMode", "AUTONOMOUS", "repositoryMode", "LOCAL")).json();
        UUID id = UUID.fromString(p.get("id").asString());
        long version = p.get("settings").get("version").asLong();
        assertThat(owner.send("PUT", "/api/v1/projects/" + id + "/settings", Map.of("targetScope", List.of("DEVELOPMENT", "TESTING"),
                "buildCommands", build, "testCommands", test, "cycleLimit", 3), "If-Match", "\"" + version + "\"").status()).isEqualTo(200);
        lifecycle.transition(id, ProjectState.DRAFT, ProjectState.ANALYSIS, null, "t");
        lifecycle.transition(id, ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING, null, "t");
        lifecycle.transition(id, ProjectState.BASELINE_PENDING, ProjectState.BASELINED, null, "t");
        return id;
    }

    private void registerBaseImage(UUID admin) {
        if (images.list().stream().noneMatch(i -> i.name().equals("shell"))) {
            images.register(admin, "shell", "aisep/base:noble", "BUILD", "Bash on Ubuntu 24.04");
        }
    }

    @Test
    @Tag("FR-EXE-014") @Tag("FR-EXE-011") @Tag("FR-EXE-002")
    void aManualBuildRunsInASandboxAndKeepsHashedEvidence() throws Exception {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        UserSummary viewer = newUser(accounts, Role.USER, false, false);
        UserSummary outsider = newUser(accounts, Role.USER, false, false);
        registerBaseImage(admin.id());
        TestHttp d = login(dev);
        UUID project = baselinedProject(d, List.of("bash build.sh"), List.of());
        d.post("/api/v1/projects/" + project + "/members", Map.of("userId", viewer.id().toString(), "role", "VIEWER"));

        assertThat(d.post("/api/v1/projects/" + project + "/builds", Map.of()).status()).as("needs a capability").isEqualTo(403);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        assertThat(d.post("/api/v1/projects/" + project + "/test-runs", Map.of()).status()).as("Tester only").isEqualTo(403);
        // The sandbox receives the project's working copy (SDD 8.3): import the source first.
        byte[] script = ("#!/bin/bash\necho \"building in $(pwd)\"\nmkdir -p /workspace/reports\n"
                + "echo '<testsuite tests=\"1\"/>' > /workspace/reports/TEST-sample.xml\n").getBytes(StandardCharsets.UTF_8);
        assertThat(d.postBytes("/api/v1/projects/" + project + "/repository/import?kind=ZIP&name=src.zip",
                new com.aisep.scm.ZipFixtures().file("build.sh", script, 0100755).file(".gitignore", "target/\n").bytes(),
                "application/octet-stream").status()).isEqualTo(201);
        assertThat(login(viewer).post("/api/v1/projects/" + project + "/builds", Map.of()).status()).isEqualTo(403);

        // FR-EXE-011: output is streamed to members on the project event stream while the run is going.
        java.util.List<String> live = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        login(viewer).stream("/api/v1/projects/" + project + "/events/stream", live::add);
        TestHttp.Response started = d.send("POST", "/api/v1/projects/" + project + "/builds", Map.of(), "Idempotency-Key", "build-1",
                "X-Correlation-Id", "corr-build-0001");
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        UUID jobId = UUID.fromString(started.json().get("jobId").asString());
        String runId = started.json().get("runId").asString();
        await().atMost(Duration.ofSeconds(60)).until(() -> jobs.find(jobId).orElseThrow().status().isTerminal());
        assertThat(jobs.find(jobId).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        // NFR-OBS-03: the request's correlation ID reaches the job and the sandbox run.
        assertThat(jdbc.sql("SELECT correlation_id FROM jobs WHERE id = :j").param("j", jobId).query(String.class).single())
                .isEqualTo("corr-build-0001");
        assertThat(jdbc.sql("SELECT correlation_id FROM sandbox_runs WHERE id = :r").param("r", UUID.fromString(runId))
                .query(String.class).single()).isEqualTo("corr-build-0001");
        await().atMost(Duration.ofSeconds(10)).until(() -> live.stream().anyMatch(l -> l.contains("\"type\":\"output\"")
                && l.contains("building in /workspace/src") && l.contains(jobId.toString())));
        await().atMost(Duration.ofSeconds(10)).until(() -> live.stream().anyMatch(l -> l.contains("job.finished")));
        java.util.List<String> seen = java.util.List.copyOf(live);
        int firstOutput = -1;
        int finished = -1;
        for (int i = 0; i < seen.size(); i++) {
            if (firstOutput < 0 && seen.get(i).contains("\"type\":\"output\"")) {
                firstOutput = i;
            }
            if (seen.get(i).contains("job.finished")) {
                finished = i;
            }
        }
        assertThat(firstOutput).as("output streamed before the run finished").isBetween(0, finished - 1);

        JsonNode run = login(viewer).get("/api/v1/runs/" + runId).json();
        assertThat(run.get("outcome").asString()).isEqualTo("EXITED");
        assertThat(run.get("exitCode").asInt()).isZero();
        assertThat(run.get("sourceAccess").asString()).isEqualTo("READ_WRITE");
        assertThat(run.get("network").asString()).isEqualTo("NONE");
        assertThat(run.get("durationMs").asLong()).isPositive();
        // aisep.sandbox.runs: count and duration by kind and outcome (NFR-OBS-02).
        io.micrometer.core.instrument.Timer runs = meters.get("aisep.sandbox.runs").tag("kind", "build").tag("outcome", "exited").timer();
        assertThat(runs.count()).isGreaterThanOrEqualTo(1);
        assertThat(runs.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS)).isPositive();
        assertThat(run.get("evidence").size()).isEqualTo(2);
        for (JsonNode e : run.get("evidence")) {
            try (InputStream in = artifacts.open(e.get("storagePath").asString())) {
                String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
                assertThat(actual).as(e.get("name").asString()).isEqualTo(e.get("sha256").asString());
            }
        }
        assertThat(run.toString()).contains("reports/TEST-sample.xml");
        assertThat(login(viewer).get("/api/v1/runs/" + runId + "/log").body()).contains("building in /workspace/src");
        assertThat(login(outsider).get("/api/v1/runs/" + runId).status()).isEqualTo(404);
        assertThat(d.send("POST", "/api/v1/projects/" + project + "/builds", Map.of(), "Idempotency-Key", "build-1")
                .json().get("jobId").asString()).as("idempotent").isEqualTo(jobId.toString());
    }

    @Test
    @Tag("ERR-13")
    void aFailedBuildKeepsItsLogAndEvidenceAndARetryIsANewAttempt() throws Exception {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        registerBaseImage(admin.id());
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        TestHttp d = login(dev);
        UUID project = baselinedProject(d, List.of("bash build.sh"), List.of());
        byte[] script = ("#!/bin/bash\necho \"compiling attempt\"\nmkdir -p /workspace/reports\n"
                + "echo '<testsuite tests=\"1\" failures=\"1\"/>' > /workspace/reports/TEST-partial.xml\n"
                + "echo 'compile error: missing symbol' >&2\nexit 3\n").getBytes(StandardCharsets.UTF_8);
        assertThat(d.postBytes("/api/v1/projects/" + project + "/repository/import?kind=ZIP&name=src.zip",
                new com.aisep.scm.ZipFixtures().file("build.sh", script, 0100755).bytes(), "application/octet-stream").status())
                .isEqualTo(201);

        // A build that fails is a result: the run keeps its log and the evidence written before the failure.
        TestHttp.Response started = d.send("POST", "/api/v1/projects/" + project + "/builds", Map.of(), "Idempotency-Key", "failing-1");
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        UUID buildJob = UUID.fromString(started.json().get("jobId").asString());
        String buildRun = started.json().get("runId").asString();
        await().atMost(Duration.ofSeconds(60)).until(() -> jobs.find(buildJob).orElseThrow().status().isTerminal());
        JsonNode failedBuild = d.get("/api/v1/runs/" + buildRun).json();
        assertThat(failedBuild.get("exitCode").asInt()).isEqualTo(3);
        assertThat(failedBuild.toString()).as("partial evidence kept").contains("reports/TEST-partial.xml");
        assertThat(d.get("/api/v1/runs/" + buildRun + "/log").body()).contains("compiling attempt").contains("compile error: missing symbol");

        // A job that fails (the image is withdrawn while the build waits in the queue) keeps its run record
        // with the reason. Another project's long build holds the only build slot meanwhile.
        UUID blockerProject = baselinedProject(d, List.of("sleep 120"), List.of());
        TestHttp.Response blocker = d.send("POST", "/api/v1/projects/" + blockerProject + "/builds", Map.of(), "Idempotency-Key", "blocker");
        assertThat(blocker.status()).as(blocker.body()).isEqualTo(202);
        UUID blockerJob = UUID.fromString(blocker.json().get("jobId").asString());
        String blockerRun = blocker.json().get("runId").asString();
        await().atMost(Duration.ofSeconds(30)).until(() -> "RUNNING".equals(d.get("/api/v1/runs/" + blockerRun).json().get("status").asString()));
        TestHttp.Response second = d.send("POST", "/api/v1/projects/" + project + "/builds", Map.of(), "Idempotency-Key", "failing-2");
        UUID shell = images.list().stream().filter(i -> i.name().equals("shell")).findFirst().orElseThrow().id();
        images.setActive(admin.id(), shell, false);
        jobs.requestCancel(blockerJob, "test: free the build slot");
        if (second.status() == 202) {
            UUID jobId = UUID.fromString(second.json().get("jobId").asString());
            String runId = second.json().get("runId").asString();
            await().atMost(Duration.ofSeconds(60)).until(() -> jobs.find(jobId).orElseThrow().status().isTerminal());
            assertThat(jobs.find(jobId).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
            JsonNode failedRun = d.get("/api/v1/runs/" + runId).json();
            assertThat(failedRun.get("outcome").asString()).isEqualTo("INFRASTRUCTURE_ERROR");
            assertThat(failedRun.get("detail").asString()).contains("no longer registered and active");

            // The retry is a new attempt: a new job and a new sandbox run; the failed ones stay as they were.
            images.setActive(admin.id(), shell, true);
            TestHttp.Response retried = d.send("POST", "/api/v1/jobs/" + jobId + "/retry", Map.of(), "Idempotency-Key", "failing-2-retry");
            assertThat(retried.status()).as(retried.body()).isEqualTo(202);
            UUID retryJob = UUID.fromString(retried.json().get("id").asString());
            assertThat(retryJob).isNotEqualTo(jobId);
            await().atMost(Duration.ofSeconds(60)).until(() -> jobs.find(retryJob).orElseThrow().status().isTerminal());
            JsonNode retryRun = null;
            for (JsonNode r : d.get("/api/v1/projects/" + project + "/runs").json()) {
                if (retryJob.toString().equals(r.path("jobId").asString(""))) {
                    retryRun = r;
                }
            }
            assertThat(retryRun).as("the retry has its own run").isNotNull();
            assertThat(retryRun.get("id").asString()).isNotEqualTo(runId);
            assertThat(d.get("/api/v1/runs/" + retryRun.get("id").asString() + "/log").body()).contains("compiling attempt");
            JsonNode afterRetry = d.get("/api/v1/runs/" + runId).json();
            assertThat(afterRetry.get("outcome").asString()).isEqualTo("INFRASTRUCTURE_ERROR");
            assertThat(afterRetry.get("jobId").asString()).isEqualTo(jobId.toString());
        } else {
            throw new AssertionError("a build with a withdrawn image should be accepted and fail in the job: " + second.body());
        }
        assertThat(d.get("/api/v1/runs/" + buildRun).json().get("evidence")).isEqualTo(failedBuild.get("evidence"));
    }

    @Test
    @Tag("FR-PRM-003") @Tag("BR-05")
    void revokingTheCapabilityStopsTheSandbox() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary tester = newUser(accounts, Role.USER, false, false);
        registerBaseImage(admin.id());
        capabilities.grant(admin.id(), tester.id(), Capability.TESTER, null);
        TestHttp t = login(tester);
        UUID project = baselinedProject(t, List.of(), List.of("sleep 120"));
        TestHttp.Response started = t.post("/api/v1/projects/" + project + "/test-runs", Map.of());
        assertThat(started.status()).isEqualTo(202);
        UUID jobId = UUID.fromString(started.json().get("jobId").asString());
        String runId = started.json().get("runId").asString();
        await().atMost(Duration.ofSeconds(30)).until(() -> "RUNNING".equals(t.get("/api/v1/runs/" + runId).json().get("status").asString()));
        capabilities.revoke(admin.id(), tester.id(), Capability.TESTER, "test");
        await().atMost(Duration.ofSeconds(30)).until(() -> jobs.find(jobId).orElseThrow().status().isTerminal());
        assertThat(jobs.find(jobId).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED_PERMISSION);
        JsonNode run = login(admin).get("/api/v1/projects/" + project + "/runs").json().get(0);
        assertThat(run.get("outcome").asString()).isEqualTo("CANCELLED");
        assertThat(run.get("sourceAccess").asString()).isEqualTo("READ_ONLY");
    }
}
