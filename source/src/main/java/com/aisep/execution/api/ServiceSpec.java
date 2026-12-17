package com.aisep.execution.api;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One service of an isolated test environment (SDD 9.5, FR-EXE-012): a hardened container on the
 * run's internal network, reachable by {@code name}, started from a runtime profile's image with the
 * project source (read-only, copied to a writable {@code /workspace/work}) and the given commands.
 * The test container starts only when every service accepts connections on its port.
 *
 * @param name DNS name on the run network (lower-case letters, digits, hyphens)
 * @param imageDigest registered image digest of the runtime profile
 * @param commands shell commands; the last one keeps the service running
 * @param env environment variables
 * @param port TCP port probed for readiness
 * @param startupTimeout how long to wait for the port
 */
public record ServiceSpec(String name, String imageDigest, List<String> commands, Map<String, String> env, int port,
        Duration startupTimeout, @Nullable String profile) {

    public ServiceSpec {
        Objects.requireNonNull(name);
        if (!name.matches("[a-z][a-z0-9-]{0,30}")) {
            throw new IllegalArgumentException("Service names are lower-case letters, digits and hyphens");
        }
        if (!imageDigest.matches("sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Services run by image digest only");
        }
        if (commands.isEmpty() || port < 1 || port > 65535) {
            throw new IllegalArgumentException("A service needs commands and a port");
        }
        commands = List.copyOf(commands);
        env = Map.copyOf(env);
    }
}
