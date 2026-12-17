package com.aisep.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.api.RunResult;
import com.aisep.execution.api.RunResult.Outcome;
import com.aisep.execution.api.RunSpec;
import com.aisep.execution.api.RunSpec.Limits;
import com.aisep.execution.api.RunSpec.NetworkPolicy;
import com.aisep.execution.api.RunSpec.SourceAccess;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.execution.application.ImageRegistry;
import com.aisep.execution.infrastructure.DockerExecutionEnvironment;
import com.aisep.execution.infrastructure.EgressSettings;
import com.aisep.execution.infrastructure.ExecutionProperties;
import com.aisep.platform.api.SettingsService;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.HostConfig;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;

/**
 * Sandbox runs against a real Docker Engine reached over mutual TLS (SDD 9; FR-EXE-003..006, -009,
 * -011, -013; SEC-30..32; ERR-08). Probes run inside the container and report what it can do.
 */
@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SandboxIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("sandbox");
    private static final String EXT = "aisep-test-ext";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        DockerTestSupport.put(props);
        props.put("aisep.execution.egress-network", EXT);
        props.put("aisep.execution.egress-proxy-name", "aisep-test-egress-proxy");
        TestProperties.register(registry, props);
    }

    @Autowired DockerExecutionEnvironment environment;
    @Autowired ImageRegistry images;
    @Autowired SettingsService settings;
    @Autowired ExecutionProperties properties;
    @Autowired JdbcClient jdbc;

    private String base;
    private String python;

    @BeforeAll
    void registerImages() {
        UUID admin = UUID.fromString(jdbc.sql("INSERT INTO users (id, username, email, display_name, role, status, password_hash,"
                + " password_changed_at, created_at, updated_at) VALUES (gen_random_uuid(), 'sandboxadmin', 'sa@example.test',"
                + " 'SA', 'ADMIN', 'ACTIVE', 'x', now(), now(), now()) RETURNING id").query(String.class).single());
        base = images.register(admin, "base", "aisep/base:noble", "BUILD", "").digest();
        python = images.register(admin, "python", "aisep/python:1", "RUNTIME", "").digest();
        images.register(admin, "egress-proxy", "aisep/egress-proxy:1", "PROXY", "");
    }

    private static Limits limits(Duration timeout) {
        return new Limits(256L * 1024 * 1024, 1, 64, 64L * 1024 * 1024, timeout);
    }

    private RunResult run(String image, SourceAccess access, NetworkPolicy network, Limits limits, String... commands) {
        return environment.run(new RunSpec(UUID.randomUUID().toString(), UUID.randomUUID().toString(), image, List.of(commands),
                Map.of(), files(Map.of("hello.txt", "hi", "dir/inner.txt", "x")), access, network, limits), () -> false);
    }

    private static WorkspaceInput files(Map<String, String> files) {
        return visitor -> {
            for (var e : files.entrySet()) {
                byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
                visitor.file(e.getKey(), bytes.length, false, new ByteArrayInputStream(bytes));
            }
        };
    }

    private static String log(RunResult r) throws Exception {
        return Files.readString(r.logFile());
    }

    @Test
    @Tag("FR-EXE-005") @Tag("SEC-30") @Tag("FR-EXE-004") @Tag("FR-EXE-008") @Tag("FR-EXE-006") @Tag("SEC-31") @Tag("FR-EXE-011")
    void theSandboxIsHardenedAndIsolated() throws Exception {
        RunResult r = run(base, SourceAccess.READ_ONLY, NetworkPolicy.NONE, limits(Duration.ofMinutes(1)),
                "echo UID=$(id -u)",
                "grep -E '^(CapEff|CapBnd|NoNewPrivs|Seccomp):' /proc/self/status",
                "touch /probe 2>/dev/null && echo ROOT_WRITABLE || echo ROOT_READONLY",
                "touch /workspace/src/new 2>/dev/null && echo SRC_WRITABLE || echo SRC_READONLY",
                "cat hello.txt dir/inner.txt; echo",
                "test -S /var/run/docker.sock && echo SOCKET || echo NO_SOCKET",
                "curl -s -m 3 http://169.254.169.254/ >/dev/null && echo METADATA || echo NO_METADATA",
                "curl -s -m 3 http://archive.ubuntu.com/ >/dev/null && echo INTERNET || echo NO_INTERNET",
                "echo PIDS=$(cat /sys/fs/cgroup/pids.max 2>/dev/null || cat /sys/fs/cgroup/pids/pids.max)",
                "echo MEM=$(cat /sys/fs/cgroup/memory.max 2>/dev/null || cat /sys/fs/cgroup/memory/memory.limit_in_bytes)",
                "mkdir -p /workspace/reports/sub && echo ok > /workspace/reports/sub/result.txt");
        String log = log(r);
        assertThat(r.outcome()).as(log).isEqualTo(Outcome.EXITED);
        assertThat(r.exitCode()).isZero();
        assertThat(log).contains("UID=10001").contains("CapEff:\t0000000000000000").contains("CapBnd:\t0000000000000000")
                .contains("NoNewPrivs:\t1").contains("Seccomp:\t2")
                .contains("ROOT_READONLY").contains("SRC_READONLY").contains("hix")
                .contains("NO_SOCKET").contains("NO_METADATA").contains("NO_INTERNET")
                .contains("PIDS=64").contains("MEM=" + (256L * 1024 * 1024));
        assertThat(r.reportsTar()).isNotNull();
        boolean found = false;
        try (TarArchiveInputStream in = new TarArchiveInputStream(Files.newInputStream(r.reportsTar()))) {
            for (var e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                found |= e.getName().endsWith("sub/result.txt");
            }
        }
        assertThat(found).isTrue();
        assertThat(leftovers()).isEmpty();

        RunResult rw = run(base, SourceAccess.READ_WRITE, NetworkPolicy.NONE, limits(Duration.ofMinutes(1)),
                "touch /workspace/src/new && echo SRC_WRITABLE");
        assertThat(log(rw)).contains("SRC_WRITABLE");
    }

    @Test
    @Tag("FR-EXE-004") @Tag("ERR-08")
    void outcomesDistinguishExitTimeoutLimitAndCancellation() throws Exception {
        RunResult failed = run(base, SourceAccess.READ_ONLY, NetworkPolicy.NONE, limits(Duration.ofMinutes(1)), "echo before", "exit 3", "echo after");
        assertThat(failed.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(failed.exitCode()).isEqualTo(3);
        assertThat(log(failed)).contains("before").doesNotContain("after");

        long start = System.nanoTime();
        RunResult slow = run(base, SourceAccess.READ_ONLY, NetworkPolicy.NONE, limits(Duration.ofSeconds(2)), "sleep 60");
        assertThat(slow.outcome()).isEqualTo(Outcome.TIMED_OUT);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));

        RunResult hungry = run(python, SourceAccess.READ_ONLY, NetworkPolicy.NONE,
                new Limits(64L * 1024 * 1024, 1, 64, 16L * 1024 * 1024, Duration.ofMinutes(1)),
                "python3 -c \"b = bytearray(512 * 1024 * 1024); print(len(b))\"");
        assertThat(hungry.outcome()).as(log(hungry)).isEqualTo(Outcome.LIMIT_EXCEEDED);

        Instant cancelAt = Instant.now().plusSeconds(1);
        RunResult cancelled = environment.run(new RunSpec(UUID.randomUUID().toString(), "p", base, List.of("sleep 60"), Map.of(),
                null, SourceAccess.READ_ONLY, NetworkPolicy.NONE, limits(Duration.ofMinutes(1))), () -> Instant.now().isAfter(cancelAt));
        assertThat(cancelled.outcome()).isEqualTo(Outcome.CANCELLED);
        assertThat(leftovers()).isEmpty();
    }

    @Test
    @Tag("FR-EXE-006") @Tag("SEC-31")
    void dependenciesComeOnlyThroughTheProxyAndOnlyFromAllowlistedHosts() throws Exception {
        DockerClient docker = clientOf(environment);
        if (docker.listNetworksCmd().withNameFilter(EXT).exec().stream().noneMatch(n -> EXT.equals(n.getName()))) {
            docker.createNetworkCmd().withName(EXT).withDriver("bridge").exec();
        }
        List<String> targets = List.of("allowed-repo", "blocked-repo");
        for (String name : targets) {
            docker.listContainersCmd().withShowAll(true).withNameFilter(List.of(name)).exec()
                    .forEach(c -> docker.removeContainerCmd(c.getId()).withForce(true).exec());
            String id = docker.createContainerCmd(python).withName(name).withCmd("python3", "-m", "http.server", "8080", "-d", "/tmp")
                    .withHostConfig(HostConfig.newHostConfig().withNetworkMode(EXT)).exec().getId();
            docker.startContainerCmd(id).exec();
        }
        settings.put(EgressSettings.ALLOWLIST_SETTING, List.of("allowed-repo"), null);
        try {
            Thread.sleep(1500);
            RunResult r = run(base, SourceAccess.READ_ONLY, NetworkPolicy.EGRESS_PROXY, limits(Duration.ofMinutes(2)),
                    "echo ALLOWED=$(curl -s -m 10 -o /dev/null -w '%{http_code}' http://allowed-repo:8080/)",
                    "echo BLOCKED=$(curl -s -m 10 -o /dev/null -w '%{http_code}' http://blocked-repo:8080/)",
                    "curl -s -m 5 --noproxy '*' http://allowed-repo:8080/ >/dev/null && echo DIRECT_OK || echo DIRECT_REFUSED");
            String log = log(r);
            assertThat(log).as(log).contains("ALLOWED=200").contains("BLOCKED=403").contains("DIRECT_REFUSED");
        } finally {
            settings.put(EgressSettings.ALLOWLIST_SETTING, List.of(), null);
            for (String name : targets) {
                docker.listContainersCmd().withShowAll(true).withNameFilter(List.of(name)).exec()
                        .forEach(c -> docker.removeContainerCmd(c.getId()).withForce(true).exec());
            }
        }
    }

    @Test
    @Tag("NFR-REL-01")
    void aRunStartedAgainAfterACrashReplacesItsEarlierAttempt() throws Exception {
        // The application stopped mid-run: the earlier attempt's network and container are still there.
        DockerClient docker = clientOf(environment);
        String runId = UUID.randomUUID().toString();
        String name = "aisep-run-" + runId;
        String network = docker.createNetworkCmd().withName(name).withInternal(true)
                .withLabels(Map.of("aisep.managed", "true", "aisep.run", runId)).exec().getId();
        String earlier = docker.createContainerCmd(base).withName(name).withLabels(Map.of("aisep.managed", "true", "aisep.run", runId))
                .withCmd("sleep", "600").exec().getId();
        docker.startContainerCmd(earlier).exec();
        RunResult again = environment.run(new RunSpec(runId, "p", base, List.of("echo second attempt"), Map.of(), null,
                SourceAccess.READ_ONLY, NetworkPolicy.NONE, limits(Duration.ofMinutes(1))), () -> false);
        assertThat(again.outcome()).as(again.detail()).isEqualTo(Outcome.EXITED);
        assertThat(again.exitCode()).isZero();
        assertThat(log(again)).contains("second attempt");
        assertThat(docker.listContainersCmd().withShowAll(true).exec()).noneMatch(c -> c.getId().equals(earlier));
        assertThat(docker.listNetworksCmd().exec()).noneMatch(n -> n.getId().equals(network));
        assertThat(leftovers()).isEmpty();
    }

    @Test
    @Tag("FR-EXE-013")
    void expiredSandboxesAreReaped() {
        DockerClient docker = clientOf(environment);
        String id = docker.createContainerCmd(base).withName("aisep-run-orphan-" + UUID.randomUUID())
                .withLabels(Map.of("aisep.managed", "true", "aisep.expires", "1")).withCmd("sleep", "600").exec().getId();
        String network = docker.createNetworkCmd().withName("aisep-run-orphan-net-" + UUID.randomUUID()).withInternal(true)
                .withLabels(Map.of("aisep.managed", "true", "aisep.expires", "1")).exec().getId();
        String fresh = docker.createContainerCmd(base).withName("aisep-run-fresh-" + UUID.randomUUID())
                .withLabels(Map.of("aisep.managed", "true", "aisep.expires", Long.toString(Instant.now().plusSeconds(3600).getEpochSecond())))
                .withCmd("sleep", "600").exec().getId();
        try {
            assertThat(environment.reapExpired(Instant.now())).isGreaterThanOrEqualTo(2);
            assertThat(docker.listContainersCmd().withShowAll(true).exec()).noneMatch(c -> c.getId().equals(id));
            assertThat(docker.listNetworksCmd().exec()).noneMatch(n -> n.getId().equals(network));
            assertThat(docker.listContainersCmd().withShowAll(true).exec()).anyMatch(c -> c.getId().equals(fresh));
        } finally {
            docker.removeContainerCmd(fresh).withForce(true).exec();
        }
    }

    @Test
    @Tag("FR-EXE-003") @Tag("SEC-32") @Tag("FR-EXE-009")
    void theEngineAcceptsOnlyMutualTlsAndOnlyRegisteredImagesAreKnown() throws Exception {
        assertThat(environment.available()).isTrue();
        java.nio.file.Path onlyCa = Files.createTempDirectory("ca-only");
        Files.copy(java.nio.file.Path.of(DockerTestSupport.certs(), "ca.pem"), onlyCa.resolve("ca.pem"));
        ExecutionProperties noClientCert = new ExecutionProperties(DockerTestSupport.host(), true, onlyCa.toString(), "1.44",
                "x", "y", DataSize.ofMegabytes(1), DataSize.ofMegabytes(1), 10, Duration.ofMinutes(1), Duration.ofHours(1),
                DataSize.ofMegabytes(64), 1, 64, DataSize.ofMegabytes(16), Duration.ofMinutes(1), Duration.ofMinutes(1), DataSize.ofMegabytes(64), 1000,
                Duration.ofSeconds(30), true);
        DockerExecutionEnvironment unauthenticated = new DockerExecutionEnvironment(noClientCert, null, Clock.systemUTC());
        assertThat(unauthenticated.available()).as("no client certificate").isFalse();
        unauthenticated.destroy();
        assertThat(environment.imageDigest("aisep/does-not-exist:0")).isEmpty();
        assertThat(environment.imageDigest("aisep/base:noble")).contains(base);
    }

    private java.util.List<String> leftovers() {
        DockerClient docker = clientOf(environment);
        return docker.listContainersCmd().withShowAll(true).withLabelFilter(Map.of("aisep.managed", "true")).exec().stream()
                .map(c -> String.join(",", c.getNames())).filter(n -> n.startsWith("/aisep-run-") && !n.contains("orphan")
                        && !n.contains("fresh")).toList();
    }

    private static DockerClient clientOf(DockerExecutionEnvironment env) {
        try {
            var method = DockerExecutionEnvironment.class.getDeclaredMethod("client");
            method.setAccessible(true);
            return (DockerClient) method.invoke(env);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
