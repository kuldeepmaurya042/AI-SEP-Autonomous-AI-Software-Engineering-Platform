package com.aisep.execution;

import java.util.Map;

/**
 * Where the execution-host tests find a container engine: {@code AISEP_TEST_DOCKER_HOST} (for example
 * {@code tcp://127.0.0.1:2376}) and {@code AISEP_TEST_DOCKER_CERTS} (directory with ca.pem, cert.pem,
 * key.pem). The build workspace runs dockerd with mutual TLS for these tests.
 */
public final class DockerTestSupport {

    private DockerTestSupport() {}

    public static String host() {
        return System.getenv().getOrDefault("AISEP_TEST_DOCKER_HOST", "tcp://127.0.0.1:2376");
    }

    public static String certs() {
        return System.getenv().getOrDefault("AISEP_TEST_DOCKER_CERTS", System.getProperty("user.home") + "/dockertls");
    }

    public static void put(Map<String, String> props) {
        props.put("aisep.execution.docker-host", host());
        props.put("aisep.execution.tls-verify", "true");
        props.put("aisep.execution.tls-cert-path", certs());
        props.put("aisep.execution.reaper-interval", "1h");
    }
}
