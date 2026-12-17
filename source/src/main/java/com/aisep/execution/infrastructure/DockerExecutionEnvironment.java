package com.aisep.execution.infrastructure;

import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.api.RunResult;
import com.aisep.execution.api.RunResult.Outcome;
import com.aisep.execution.api.RunSpec;
import com.aisep.execution.api.ServiceSpec;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.execution.api.RunSpec.NetworkPolicy;
import com.aisep.execution.api.RunSpec.SourceAccess;
import com.aisep.platform.spi.ConnectionCheck;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.ContainerNetwork;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Network;
import com.github.dockerjava.api.model.Statistics;
import com.github.dockerjava.api.model.Volume;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * {@link ExecutionEnvironment} on the Docker Engine API (SDD 9). Every run gets a fresh internal
 * network and a hardened container (non-root, read-only root, no capabilities, no-new-privileges,
 * default seccomp, CPU/memory/PID/tmpfs limits, no host mounts, no engine socket), labelled for
 * orphan reaping, and both are removed afterwards. The client authenticates with mutual TLS.
 */
@Component
public class DockerExecutionEnvironment implements ExecutionEnvironment, ConnectionCheck, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DockerExecutionEnvironment.class);
    static final String MANAGED = "aisep.managed";
    static final String EXPIRES = "aisep.expires";
    static final int RUNNER_UID = 10001;

    private final ExecutionProperties properties;
    private final EgressSettings egress;
    private final Clock clock;
    private volatile @Nullable DockerClient client;

    public DockerExecutionEnvironment(ExecutionProperties properties, EgressSettings egress, Clock clock) {
        this.properties = properties;
        this.egress = egress;
        this.clock = clock;
    }

    DockerClient client() {
        DockerClient c = client;
        if (c == null) {
            synchronized (this) {
                c = client;
                if (c == null) {
                    DefaultDockerClientConfig.Builder builder = DefaultDockerClientConfig.createDefaultConfigBuilder()
                            .withDockerHost(properties.dockerHost())
                            .withApiVersion(properties.apiVersion())
                            .withDockerTlsVerify(properties.tlsVerify());
                    if (properties.tlsCertPath() != null) {
                        builder.withDockerCertPath(properties.tlsCertPath());
                    }
                    DockerClientConfig config = builder.build();
                    ApacheDockerHttpClient http = new ApacheDockerHttpClient.Builder()
                            .dockerHost(config.getDockerHost())
                            .sslConfig(config.getSSLConfig())
                            .maxConnections(64)
                            .connectionTimeout(Duration.ofSeconds(10))
                            .responseTimeout(Duration.ofMinutes(10))
                            .build();
                    c = DockerClientImpl.getInstance(config, http);
                    client = c;
                }
            }
        }
        return c;
    }

    @Override
    public boolean available() {
        try {
            client().pingCmd().exec();
            return true;
        } catch (RuntimeException e) {
            log.debug("Execution host not reachable: {}", e.getMessage());
            return false;
        }
    }

    // Test connection (FR-CFG-003) ------------------------------------------------------------------

    @Override
    public String name() {
        return "execution-host";
    }

    @Override
    public String title() {
        return "Execution host (Docker over mutual TLS)";
    }

    @Override
    public boolean configured() {
        return !properties.dockerHost().isBlank();
    }

    /** Pings the engine and reads its version over the configured mutual-TLS connection. */
    @Override
    public ConnectionCheck.Result check() {
        long start = System.nanoTime();
        try {
            client().pingCmd().exec();
            com.github.dockerjava.api.model.Version v = client().versionCmd().exec();
            return ConnectionCheck.Result.ok("Docker Engine " + v.getVersion() + " (API " + v.getApiVersion() + ", "
                    + v.getOperatingSystem() + ") at " + properties.dockerHost() + (properties.tlsVerify() ? " with mutual TLS" : ""),
                    Duration.ofNanos(System.nanoTime() - start));
        } catch (RuntimeException e) {
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            String message = root.getMessage() == null ? "" : ": " + root.getMessage().replaceAll("[\\r\\n]+", " ");
            return ConnectionCheck.Result.failed(root.getClass().getSimpleName()
                    + (message.length() > 300 ? message.substring(0, 300) : message), Duration.ofNanos(System.nanoTime() - start));
        }
    }

    @Override
    public Optional<String> imageDigest(String reference) {
        try {
            return Optional.ofNullable(client().inspectImageCmd(reference).exec().getId());
        } catch (NotFoundException e) {
            return Optional.empty();
        }
    }

    @Override
    public java.io.InputStream saveImage(String digest) {
        if (!digest.matches("sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Images are exported by digest only");
        }
        return client().saveImageCmd(digest).exec();
    }

    @Override
    public RunResult run(RunSpec spec, RunControl control) {
        Instant started = clock.instant();
        Path logFile;
        try {
            logFile = Files.createTempFile("aisep-run-", ".log");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create a log file", e);
        }
        String name = "aisep-run-" + spec.runId();
        Map<String, String> labels = labels(spec, started);
        String networkId = null;
        String containerId = null;
        boolean proxyAttached = false;
        List<String> serviceIds = new ArrayList<>();
        try (OutputStream logOut = Files.newOutputStream(logFile)) {
            DockerClient docker = client();
            // NFR-REL-01: a run started again after the application stopped mid-run (lease reclaimed)
            // finds its earlier attempt's sandbox; that attempt is removed and the run starts afresh.
            removeEarlierAttempt(docker, spec.runId().toString(), name);
            networkId = docker.createNetworkCmd().withName(name).withDriver("bridge").withInternal(true)
                    .withLabels(labels).exec().getId();
            Map<String, String> env = new HashMap<>(spec.env());
            if (spec.network() == NetworkPolicy.EGRESS_PROXY) {
                attachProxy(docker, name, labels);
                proxyAttached = true;
                env.put("HTTP_PROXY", "http://egress-proxy:3128");
                env.put("HTTPS_PROXY", "http://egress-proxy:3128");
                env.put("http_proxy", "http://egress-proxy:3128");
                env.put("https_proxy", "http://egress-proxy:3128");
                env.put("NO_PROXY", "localhost,127.0.0.1");
            }
            for (ServiceSpec service : spec.services()) {
                String serviceId = startService(docker, spec, service, name, labels);
                serviceIds.add(serviceId);
                String problem = awaitReady(docker, serviceId, service);
                if (problem != null) {
                    appendServiceLogs(docker, spec, serviceIds, logOut);
                    return new RunResult(Outcome.ENVIRONMENT_FAILED, null, Duration.between(started, clock.instant()), null,
                            logFile, null, "Test environment service " + service.name() + " " + problem, null);
                }
            }
            CreateContainerResponse created = docker.createContainerCmd(spec.imageDigest())
                    .withName(name)
                    .withUser(RUNNER_UID + ":" + RUNNER_UID)
                    .withWorkingDir("/workspace/src")
                    .withEntrypoint("/bin/bash", "-e", "-o", "pipefail", "-c")
                    .withCmd(String.join("\n", spec.commands()))
                    .withEnv(env.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList())
                    .withLabels(labels)
                    .withVolumes(new Volume("/workspace"))
                    .withNetworkDisabled(false)
                    .withHostConfig(hostConfig(spec, name))
                    .exec();
            containerId = created.getId();
            docker.copyArchiveToContainerCmd(containerId).withRemotePath("/workspace")
                    .withTarInputStream(workspaceTar(spec)).exec();
            docker.startContainerCmd(containerId).exec();

            LogSink sink = new LogSink(logOut, properties.maxLogSize().toBytes(), control);
            Closeable logs = docker.logContainerCmd(containerId).withStdOut(true).withStdErr(true).withFollowStream(true)
                    .exec(sink);
            AtomicLong peak = new AtomicLong(-1);
            Instant deadline = started.plus(spec.limits().timeout());
            Outcome forced = null;
            long lastStats = 0;
            while (true) {
                InspectContainerResponse.ContainerState state = docker.inspectContainerCmd(containerId).exec().getState();
                if (!Boolean.TRUE.equals(state.getRunning())) {
                    break;
                }
                if (clock.instant().isAfter(deadline)) {
                    forced = Outcome.TIMED_OUT;
                } else if (control.cancelRequested()) {
                    forced = Outcome.CANCELLED;
                }
                if (forced != null) {
                    kill(docker, containerId);
                    break;
                }
                if (System.nanoTime() - lastStats > TimeUnit.SECONDS.toNanos(2)) {
                    sampleMemory(docker, containerId, peak);
                    lastStats = System.nanoTime();
                }
                Thread.sleep(250);
            }
            sink.awaitCompletion(5, TimeUnit.SECONDS);
            logs.close();
            InspectContainerResponse.ContainerState state = docker.inspectContainerCmd(containerId).exec().getState();
            Integer exit = state.getExitCodeLong() == null ? null : state.getExitCodeLong().intValue();
            Outcome outcome;
            String detail;
            if (forced == Outcome.TIMED_OUT) {
                outcome = Outcome.TIMED_OUT;
                detail = "Stopped after the time limit of " + spec.limits().timeout();
            } else if (forced == Outcome.CANCELLED) {
                outcome = Outcome.CANCELLED;
                detail = "Cancelled";
            } else if (Boolean.TRUE.equals(state.getOOMKilled())) {
                outcome = Outcome.LIMIT_EXCEEDED;
                detail = "Stopped by the memory limit of " + spec.limits().memoryBytes() + " bytes";
            } else if (exit != null && exit == 137) {
                // Killed by SIGKILL without AI-SEP stopping it. Podman with crun on cgroup v1 does not
                // report OOMKilled; the kernel's memory limit is the cause in practice (FR-EXE-001).
                outcome = Outcome.LIMIT_EXCEEDED;
                detail = "Killed (SIGKILL, exit code 137), most likely by the memory limit of " + spec.limits().memoryBytes()
                        + " bytes; the engine did not report the cause";
            } else {
                outcome = Outcome.EXITED;
                detail = "Exited with code " + exit;
            }
            if (sink.truncated()) {
                detail += "; log truncated at " + properties.maxLogSize();
            }
            appendServiceLogs(docker, spec, serviceIds, logOut);
            Path reports = copyReports(docker, containerId);
            Path workspaceOut = null;
            if (spec.sourceAccess() == RunSpec.SourceAccess.READ_WRITE && spec.workspace() != null && outcome == Outcome.EXITED) {
                try {
                    workspaceOut = copyOut(docker, containerId, "/workspace/src/.", properties.maxWorkspaceSize().toBytes(), "aisep-src-");
                } catch (IOException e) {
                    detail += "; changed source not taken back: " + e.getMessage();
                }
            }
            return new RunResult(outcome, outcome == Outcome.EXITED ? exit : null,
                    Duration.between(started, clock.instant()), peak.get() < 0 ? null : peak.get(), logFile, reports, detail,
                    workspaceOut);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return infrastructureError(started, logFile, "Interrupted");
        } catch (RuntimeException | IOException e) {
            log.warn("Sandbox run {} failed in the infrastructure", spec.runId(), e);
            return infrastructureError(started, logFile, hostRefusal(e));
        } finally {
            for (String serviceId : serviceIds) {
                cleanup(serviceId, null, false, name);
            }
            cleanup(containerId, networkId, proxyAttached, name);
        }
    }

    // Test environment services (SDD 9.5) -----------------------------------------------------------

    private String startService(DockerClient docker, RunSpec spec, ServiceSpec service, String runName,
            Map<String, String> labels) throws IOException {
        Map<String, String> serviceLabels = new HashMap<>(labels);
        serviceLabels.put("aisep.service", service.name());
        String script = "cp -a /workspace/src/. /workspace/work/ 2>/dev/null || true; chmod -R u+w /workspace/work\n"
                + "cd /workspace/work\n"
                + String.join("\n", service.commands());
        String id = docker.createContainerCmd(service.imageDigest())
                .withName(runName + "-svc-" + service.name())
                .withUser(RUNNER_UID + ":" + RUNNER_UID)
                .withWorkingDir("/workspace/work")
                .withEntrypoint("/bin/bash", "-e", "-o", "pipefail", "-c")
                .withCmd(script)
                .withEnv(service.env().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList())
                .withLabels(serviceLabels)
                .withVolumes(new Volume("/workspace"))
                .withHostConfig(hostConfig(spec, runName))
                .withAliases(service.name())
                .exec().getId();
        RunSpec serviceWorkspace = new RunSpec(spec.runId(), spec.projectId(), service.imageDigest(), service.commands(), Map.of(),
                spec.workspace(), SourceAccess.READ_ONLY, spec.network(), spec.limits(), spec.inputs(), List.of());
        docker.copyArchiveToContainerCmd(id).withRemotePath("/workspace").withTarInputStream(workspaceTar(serviceWorkspace)).exec();
        docker.startContainerCmd(id).exec();
        return id;
    }

    /** Null when the service accepts TCP connections on its port; otherwise why not. */
    private @Nullable String awaitReady(DockerClient docker, String containerId, ServiceSpec service) throws InterruptedException {
        Instant deadline = clock.instant().plus(service.startupTimeout());
        while (clock.instant().isBefore(deadline)) {
            InspectContainerResponse.ContainerState state = docker.inspectContainerCmd(containerId).exec().getState();
            if (!Boolean.TRUE.equals(state.getRunning())) {
                return "stopped before it was ready (exit code " + state.getExitCodeLong() + ")";
            }
            try {
                var exec = docker.execCreateCmd(containerId).withAttachStdout(true)
                        .withCmd("bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/" + service.port()).exec();
                docker.execStartCmd(exec.getId()).exec(new ResultCallback.Adapter<Frame>()).awaitCompletion(5, TimeUnit.SECONDS);
                Long code = docker.inspectExecCmd(exec.getId()).exec().getExitCodeLong();
                if (code != null && code == 0) {
                    return null;
                }
            } catch (com.github.dockerjava.api.exception.ConflictException e) {
                continue; // stopped between the state check and the probe; the next check reports it
            }
            Thread.sleep(500);
        }
        return "did not accept connections on port " + service.port() + " within " + service.startupTimeout();
    }

    /** Appends each service's output to the run log, prefixed with its name and capped per service. */
    private void appendServiceLogs(DockerClient docker, RunSpec spec, List<String> serviceIds, OutputStream logOut) {
        for (int i = 0; i < serviceIds.size(); i++) {
            String prefix = "[service " + spec.services().get(i).name() + "] ";
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            try {
                docker.logContainerCmd(serviceIds.get(i)).withStdOut(true).withStdErr(true).withTail(500)
                        .exec(new ResultCallback.Adapter<Frame>() {
                            @Override
                            public void onNext(Frame frame) {
                                if (frame.getPayload() != null && buffer.size() < 256 * 1024) {
                                    buffer.writeBytes(frame.getPayload());
                                }
                            }
                        }).awaitCompletion(5, TimeUnit.SECONDS);
                StringBuilder out = new StringBuilder();
                for (String line : buffer.toString(StandardCharsets.UTF_8).split("\n")) {
                    out.append(prefix).append(line).append('\n');
                }
                synchronized (logOut) {
                    logOut.write(out.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                log.debug("Could not read logs of service {}: {}", spec.services().get(i).name(), e.getMessage());
            }
        }
    }

    private RunResult infrastructureError(Instant started, Path logFile, String detail) {
        return new RunResult(Outcome.INFRASTRUCTURE_ERROR, null, Duration.between(started, clock.instant()), null,
                logFile, null, detail, null);
    }

    private HostConfig hostConfig(RunSpec spec, String networkName) {
        long memory = spec.limits().memoryBytes();
        return HostConfig.newHostConfig()
                .withNetworkMode(networkName)
                .withReadonlyRootfs(true)
                .withCapDrop(Capability.ALL)
                .withSecurityOpts(List.of("no-new-privileges:true"))
                .withPrivileged(false)
                .withMemory(memory)
                .withMemorySwap(memory)
                .withNanoCPUs((long) (spec.limits().cpus() * 1_000_000_000L))
                .withPidsLimit(spec.limits().pids())
                .withTmpFs(Map.of("/tmp", "rw,noexec,nosuid,nodev,size=" + spec.limits().tmpfsBytes()))
                .withInit(true)
                .withAutoRemove(false);
    }

    private Map<String, String> labels(RunSpec spec, Instant started) {
        Map<String, String> labels = new HashMap<>();
        labels.put(MANAGED, "true");
        labels.put("aisep.run", spec.runId());
        labels.put("aisep.project", spec.projectId());
        // NFR-OBS-03: the request's correlation ID follows the run onto the execution host.
        String correlation = com.aisep.shared.Correlation.current();
        if (correlation != null) {
            labels.put("aisep.correlation-id", correlation);
        }
        labels.put(EXPIRES, Long.toString(started.plus(spec.limits().timeout()).plus(properties.expiryMargin()).getEpochSecond()));
        return labels;
    }

    /** Workspace as a tar: sources under src/ (owned by root and not writable when read-only), reports/ writable. */
    private InputStream workspaceTar(RunSpec spec) throws IOException {
        Path tar = Files.createTempFile("aisep-ws-", ".tar");
        boolean readOnly = spec.sourceAccess() == SourceAccess.READ_ONLY;
        int owner = readOnly ? 0 : RUNNER_UID;
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(tar))) {
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            out.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            directory(out, "src/", owner, readOnly ? 0555 : 0755);
            directory(out, "reports/", RUNNER_UID, 0755);
            directory(out, "work/", RUNNER_UID, 0755);
            for (Map.Entry<String, WorkspaceInput> input : new java.util.TreeMap<>(spec.inputs()).entrySet()) {
                String root = input.getKey() + "/";
                directory(out, root, 0, 0555);
                java.util.Set<String> inputDirs = new java.util.HashSet<>();
                input.getValue().visit((path, size, executable, content) -> {
                    String clean = WorkspacePaths.normalize(path);
                    String parent = clean.contains("/") ? clean.substring(0, clean.lastIndexOf('/')) : "";
                    StringBuilder prefix = new StringBuilder();
                    for (String part : parent.isEmpty() ? new String[0] : parent.split("/")) {
                        prefix.append(part).append('/');
                        if (inputDirs.add(prefix.toString())) {
                            directory(out, root + prefix, 0, 0555);
                        }
                    }
                    TarArchiveEntry entry = new TarArchiveEntry(root + clean);
                    entry.setSize(size);
                    entry.setIds(0, 0);
                    entry.setMode(executable ? 0555 : 0444);
                    out.putArchiveEntry(entry);
                    content.transferTo(out);
                    out.closeArchiveEntry();
                });
            }
            if (spec.workspace() != null) {
                java.util.Set<String> dirs = new java.util.HashSet<>();
                spec.workspace().visit((path, size, executable, content) -> {
                    String clean = WorkspacePaths.normalize(path);
                    String parent = clean.contains("/") ? clean.substring(0, clean.lastIndexOf('/')) : "";
                    StringBuilder prefix = new StringBuilder();
                    for (String part : parent.isEmpty() ? new String[0] : parent.split("/")) {
                        prefix.append(part).append('/');
                        if (dirs.add(prefix.toString())) {
                            directory(out, "src/" + prefix, owner, readOnly ? 0555 : 0755);
                        }
                    }
                    TarArchiveEntry entry = new TarArchiveEntry("src/" + clean);
                    entry.setSize(size);
                    entry.setIds(owner, owner);
                    entry.setMode(readOnly ? (executable ? 0555 : 0444) : (executable ? 0755 : 0644));
                    out.putArchiveEntry(entry);
                    content.transferTo(out);
                    out.closeArchiveEntry();
                });
            }
            out.finish();
        }
        return new java.io.FilterInputStream(Files.newInputStream(tar)) {
            @Override
            public void close() throws IOException {
                super.close();
                Files.deleteIfExists(tar);
            }
        };
    }

    private static void directory(TarArchiveOutputStream out, String name, int owner, int mode) throws IOException {
        TarArchiveEntry dir = new TarArchiveEntry(name);
        dir.setIds(owner, owner);
        dir.setMode(040000 | mode);
        out.putArchiveEntry(dir);
        out.closeArchiveEntry();
    }

    /** Copies a container path out as a tar, bounded in size; null when the path does not exist. */
    private @Nullable Path copyOut(DockerClient docker, String containerId, String path, long max, String prefix) throws IOException {
        Path tar = Files.createTempFile(prefix, ".tar");
        try (InputStream in = docker.copyArchiveFromContainerCmd(containerId, path).exec();
                OutputStream out = Files.newOutputStream(tar)) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > max) {
                    Files.deleteIfExists(tar);
                    throw new IOException("the source tree exceeds " + max + " bytes");
                }
                out.write(buffer, 0, n);
            }
        } catch (NotFoundException e) {
            Files.deleteIfExists(tar);
            return null;
        }
        return tar;
    }

    private @Nullable Path copyReports(DockerClient docker, String containerId) throws IOException {
        Path tar = Files.createTempFile("aisep-reports-", ".tar");
        long max = properties.maxReportsSize().toBytes();
        try (InputStream in = docker.copyArchiveFromContainerCmd(containerId, "/workspace/reports/.").exec();
                OutputStream out = Files.newOutputStream(tar)) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > max) {
                    throw new IOException("Reports exceed " + properties.maxReportsSize());
                }
                out.write(buffer, 0, n);
            }
        } catch (NotFoundException e) {
            Files.deleteIfExists(tar);
            return null;
        }
        return tar;
    }

    private void sampleMemory(DockerClient docker, String containerId, AtomicLong peak) {
        try {
            var callback = new ResultCallback.Adapter<Statistics>() {
                volatile @Nullable Statistics stats;

                @Override
                public void onNext(Statistics s) {
                    stats = s;
                    try {
                        close();
                    } catch (IOException ignored) {
                        // closing a finished stream
                    }
                }
            };
            docker.statsCmd(containerId).withNoStream(true).exec(callback).awaitCompletion(3, TimeUnit.SECONDS);
            Statistics s = callback.stats;
            if (s != null && s.getMemoryStats() != null) {
                Long usage = s.getMemoryStats().getMaxUsage() != null ? s.getMemoryStats().getMaxUsage() : s.getMemoryStats().getUsage();
                if (usage != null) {
                    peak.accumulateAndGet(usage, Math::max);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.debug("Could not sample memory of {}: {}", containerId, e.getMessage());
        }
    }

    private static void kill(DockerClient docker, String containerId) {
        try {
            docker.killContainerCmd(containerId).exec();
        } catch (RuntimeException e) {
            log.debug("Kill of {} failed: {}", containerId, e.getMessage());
        }
    }

    // Egress proxy (SDD 9.3) -----------------------------------------------------------------------

    private synchronized void attachProxy(DockerClient docker, String runNetwork, Map<String, String> labels) throws IOException {
        EgressSettings.Proxy proxy = egress.proxy()
                .orElseThrow(() -> new IllegalStateException("No egress proxy image is registered"));
        String external = properties.egressNetwork();
        if (docker.listNetworksCmd().withNameFilter(external).exec().stream().noneMatch(n -> external.equals(n.getName()))) {
            docker.createNetworkCmd().withName(external).withDriver("bridge").withLabels(Map.of("aisep.egress", "true")).exec();
        }
        String name = properties.egressProxyName();
        Optional<Container> existing = docker.listContainersCmd().withShowAll(true).withNameFilter(List.of(name)).exec().stream()
                .filter(c -> c.getNames() != null && List.of(c.getNames()).contains("/" + name)).findFirst();
        if (existing.isPresent() && !proxy.imageDigest().equals(existing.get().getImageId())) {
            docker.removeContainerCmd(existing.get().getId()).withForce(true).exec();
            existing = Optional.empty();
        }
        String proxyId;
        if (existing.isEmpty()) {
            proxyId = docker.createContainerCmd(proxy.imageDigest()).withName(name)
                    .withLabels(Map.of("aisep.egress", "true"))
                    .withHostConfig(HostConfig.newHostConfig().withNetworkMode(external)
                            .withCapDrop(Capability.ALL).withSecurityOpts(List.of("no-new-privileges:true"))
                            .withRestartPolicy(com.github.dockerjava.api.model.RestartPolicy.unlessStoppedRestart())
                            .withMemory(256L * 1024 * 1024).withPidsLimit(256L))
                    .exec().getId();
        } else {
            proxyId = existing.get().getId();
        }
        // The allowlist is written on every run, so admin changes apply to the next run.
        byte[] allowlist = (String.join("\n", proxy.allowlist()) + "\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(tar)) {
            TarArchiveEntry entry = new TarArchiveEntry("allowlist.txt");
            entry.setSize(allowlist.length);
            entry.setMode(0644);
            entry.setIds(13, 13);
            out.putArchiveEntry(entry);
            out.write(allowlist);
            out.closeArchiveEntry();
        }
        boolean running = Boolean.TRUE.equals(docker.inspectContainerCmd(proxyId).exec().getState().getRunning());
        docker.copyArchiveToContainerCmd(proxyId).withRemotePath("/etc/squid")
                .withTarInputStream(new ByteArrayInputStream(tar.toByteArray())).exec();
        if (running) {
            // Podman requires an exec to attach at least one stream; Docker accepts it too.
            var exec = docker.execCreateCmd(proxyId).withAttachStdout(true).withAttachStderr(true)
                    .withCmd("squid", "-k", "reconfigure").exec();
            try {
                docker.execStartCmd(exec.getId()).exec(new ResultCallback.Adapter<Frame>()).awaitCompletion(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else {
            docker.startContainerCmd(proxyId).exec();
        }
        docker.connectToNetworkCmd().withContainerId(proxyId).withNetworkId(runNetwork)
                .withContainerNetwork(new ContainerNetwork().withAliases("egress-proxy")).exec();
        waitForProxy(docker, proxyId);
    }

    private static void waitForProxy(DockerClient docker, String proxyId) {
        for (int i = 0; i < 40; i++) {
            try {
                var exec = docker.execCreateCmd(proxyId).withAttachStdout(true)
                        .withCmd("bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/3128").exec();
                docker.execStartCmd(exec.getId()).exec(new ResultCallback.Adapter<Frame>()).awaitCompletion(5, TimeUnit.SECONDS);
                Long code = docker.inspectExecCmd(exec.getId()).exec().getExitCodeLong();
                if (code != null && code == 0) {
                    return;
                }
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new IllegalStateException("The egress proxy did not start listening");
    }

    // Cleanup and reaping (FR-EXE-013) ----------------------------------------------------------------

    private void cleanup(@Nullable String containerId, @Nullable String networkId, boolean proxyAttached, String name) {
        DockerClient docker;
        try {
            docker = client();
        } catch (RuntimeException e) {
            return;
        }
        if (containerId != null) {
            try {
                docker.removeContainerCmd(containerId).withForce(true).withRemoveVolumes(true).exec();
            } catch (RuntimeException e) {
                log.warn("Could not remove sandbox {}; the reaper will retry", name);
            }
        }
        if (proxyAttached && networkId != null) {
            try {
                docker.disconnectFromNetworkCmd().withNetworkId(networkId).withContainerId(properties.egressProxyName())
                        .withForce(true).exec();
            } catch (RuntimeException e) {
                log.debug("Proxy disconnect from {} failed: {}", name, e.getMessage());
            }
        }
        if (networkId != null) {
            try {
                docker.removeNetworkCmd(networkId).exec();
            } catch (RuntimeException e) {
                log.warn("Could not remove network {}; the reaper will retry", name);
            }
        }
    }

    /** Removes the containers and network of an earlier attempt of the same run, if any are left. */
    private void removeEarlierAttempt(DockerClient docker, String runId, String name) {
        List<Container> left = docker.listContainersCmd().withShowAll(true).withLabelFilter(Map.of("aisep.run", runId)).exec();
        for (Container c : left) {
            docker.removeContainerCmd(c.getId()).withForce(true).withRemoveVolumes(true).exec();
        }
        for (Network n : docker.listNetworksCmd().withNameFilter(name).exec()) {
            if (!name.equals(n.getName())) {
                continue;
            }
            if (n.getContainers() != null) {
                for (String cid : new ArrayList<>(n.getContainers().keySet())) {
                    docker.disconnectFromNetworkCmd().withNetworkId(n.getId()).withContainerId(cid).withForce(true).exec();
                }
            }
            docker.removeNetworkCmd(n.getId()).exec();
        }
        if (!left.isEmpty()) {
            log.warn("Run {} is starting again; removed {} sandbox container(s) of its earlier attempt", runId, left.size());
        }
    }

    @Override
    public int reapExpired(Instant now) {
        DockerClient docker = client();
        int removed = 0;
        for (Container c : docker.listContainersCmd().withShowAll(true).withLabelFilter(Map.of(MANAGED, "true")).exec()) {
            if (expired(c.getLabels(), now)) {
                try {
                    docker.removeContainerCmd(c.getId()).withForce(true).withRemoveVolumes(true).exec();
                    removed++;
                } catch (RuntimeException e) {
                    log.warn("Reaper could not remove container {}", c.getId());
                }
            }
        }
        for (Network n : docker.listNetworksCmd().withFilter("label", List.of(MANAGED + "=true")).exec()) {
            if (expired(n.getLabels(), now)) {
                try {
                    if (n.getContainers() != null) {
                        for (String cid : new ArrayList<>(n.getContainers().keySet())) {
                            docker.disconnectFromNetworkCmd().withNetworkId(n.getId()).withContainerId(cid).withForce(true).exec();
                        }
                    }
                    docker.removeNetworkCmd(n.getId()).exec();
                    removed++;
                } catch (RuntimeException e) {
                    log.warn("Reaper could not remove network {}", n.getName());
                }
            }
        }
        return removed;
    }

    private static boolean expired(@Nullable Map<String, String> labels, Instant now) {
        if (labels == null || labels.get(EXPIRES) == null) {
            return false;
        }
        try {
            return Long.parseLong(labels.get(EXPIRES)) < now.getEpochSecond();
        } catch (NumberFormatException e) {
            return true;
        }
    }

    @Override
    public void destroy() throws IOException {
        DockerClient c = client;
        if (c != null) {
            c.close();
        }
    }

    /** Writes container output to the log file up to a size limit and passes lines to the listener. */
    static final class LogSink extends ResultCallback.Adapter<Frame> {
        private final OutputStream out;
        private final long max;
        private final RunControl control;
        private long written;
        private volatile boolean truncated;

        LogSink(OutputStream out, long max, RunControl control) {
            this.out = out;
            this.max = max;
            this.control = control;
        }

        @Override
        public void onNext(Frame frame) {
            byte[] payload = frame.getPayload();
            if (payload == null) {
                return;
            }
            try {
                synchronized (this) {
                    if (written + payload.length <= max) {
                        out.write(payload);
                        written += payload.length;
                    } else if (!truncated) {
                        truncated = true;
                        out.write("\n[log truncated]\n".getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            for (String line : new String(payload, StandardCharsets.UTF_8).split("\n")) {
                if (!line.isEmpty()) {
                    control.onOutput(line);
                }
            }
        }

        boolean truncated() {
            return truncated;
        }
    }

    /**
     * What the execution host said, for the run's detail and the job error. Docker's own refusal
     * (HTTP 400/409/500 from the engine, for example a host without CPU limits) is passed on, because
     * it names what an administrator must fix; other failures keep only their type.
     */
    static String hostRefusal(Exception e) {
        if (e instanceof com.github.dockerjava.api.exception.DockerException d && d.getMessage() != null) {
            String message = d.getMessage().replaceAll("(?s)^Status \\d+: ", "").replaceAll("[\\r\\n]+", " ").strip();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"message\"\\s*:\\s*\"([^\"]{1,400})\"").matcher(message);
            String said = m.find() ? m.group(1) : message.substring(0, Math.min(400, message.length()));
            String hint = said.contains("NanoCPUs") || said.contains("cgroup")
                    ? " The execution host must enforce CPU and memory limits (cgroups); see the Administrator Manual." : "";
            return "Execution host refused the sandbox: " + said + "." + hint;
        }
        return "Execution host error: " + e.getClass().getSimpleName();
    }
}
