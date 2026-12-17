package com.aisep.execution.api;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Everything a sandbox run needs (SDD 9.2–9.4). The image is always a registered digest.
 *
 * @param runId stable ID used for container and network names and labels
 * @param projectId owning project, for labels and workspace isolation (FR-EXE-007)
 * @param imageDigest {@code sha256:…} of a registered image (FR-EXE-009)
 * @param commands shell commands, run in order with {@code bash -e}; the run stops at the first failure
 * @param env extra environment variables (never secrets of the platform)
 * @param workspace files placed under {@code /workspace/src}, or null for an empty workspace
 * @param sourceAccess read-only for Tester, Security Tester and Documentation runs (FR-EXE-008)
 * @param network NONE, or EGRESS_PROXY for dependency downloads through the allowlisted proxy
 * @param limits CPU, memory, PIDs, tmpfs and wall-clock limits (FR-EXE-004)
 * @param inputs further read-only inputs, each placed under {@code /workspace/<name>} (for example the
 *     test assets under {@code tests}); {@code /workspace/work} is always an empty writable folder
 * @param services test environment services started first on the run's network (SDD 9.5)
 */
public record RunSpec(
        String runId,
        String projectId,
        String imageDigest,
        List<String> commands,
        Map<String, String> env,
        @Nullable WorkspaceInput workspace,
        SourceAccess sourceAccess,
        NetworkPolicy network,
        Limits limits,
        Map<String, WorkspaceInput> inputs,
        List<ServiceSpec> services) {

    public RunSpec(String runId, String projectId, String imageDigest, List<String> commands, Map<String, String> env,
            @Nullable WorkspaceInput workspace, SourceAccess sourceAccess, NetworkPolicy network, Limits limits) {
        this(runId, projectId, imageDigest, commands, env, workspace, sourceAccess, network, limits, Map.of(), List.of());
    }

    public RunSpec {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(projectId);
        if (!imageDigest.matches("sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Sandbox images run by digest only");
        }
        if (commands.isEmpty()) {
            throw new IllegalArgumentException("At least one command is needed");
        }
        commands = List.copyOf(commands);
        env = Map.copyOf(env);
        for (String name : inputs.keySet()) {
            if (!name.matches("[a-z][a-z0-9-]{0,30}") || List.of("src", "reports", "work").contains(name)) {
                throw new IllegalArgumentException("Invalid input folder " + name);
            }
        }
        inputs = Map.copyOf(inputs);
        services = List.copyOf(services);
    }

    public enum SourceAccess { READ_ONLY, READ_WRITE }

    public enum NetworkPolicy { NONE, EGRESS_PROXY }

    /** Resource limits; memory swap is disabled by setting swap equal to memory. */
    public record Limits(long memoryBytes, double cpus, long pids, long tmpfsBytes, Duration timeout) {
        public Limits {
            if (memoryBytes < 16 * 1024 * 1024 || cpus <= 0 || pids < 16 || tmpfsBytes < 1024 * 1024
                    || timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("Invalid sandbox limits");
            }
        }
    }
}
