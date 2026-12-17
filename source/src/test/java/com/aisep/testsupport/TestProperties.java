package com.aisep.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Test configuration set programmatically, as allowed by the master spec (§3.1). */
public final class TestProperties {

    /** A fixed 32-byte test key; never used outside tests. */
    public static final String TEST_MASTER_KEYS = "v1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

    private TestProperties() {}

    public static Map<String, String> forDatabase(String database) {
        Map<String, String> props = new LinkedHashMap<>();
        String url = EmbeddedPostgresSupport.jdbcUrl(database);
        props.put("spring.datasource.url", url);
        props.put("spring.datasource.username", EmbeddedPostgresSupport.APP);
        props.put("spring.datasource.password", EmbeddedPostgresSupport.APP_PASSWORD);
        props.put("spring.flyway.url", url);
        props.put("spring.flyway.user", EmbeddedPostgresSupport.OWNER);
        props.put("spring.flyway.password", EmbeddedPostgresSupport.OWNER_PASSWORD);
        // At JVM exit the embedded server may stop before Spring contexts close; fail fast then.
        props.put("spring.datasource.hikari.connection-timeout", "250");
        props.put("spring.datasource.hikari.validation-timeout", "250");
        props.put("aisep.storage.root", tempStorage().toString());
        // Tests talk plain HTTP and log in many times from one address.
        props.put("aisep.security.secure-cookies", "false");
        props.put("aisep.security.login-limit-per-ip", "10000");
        props.put("aisep.security.login-limit-per-account", "10000");
        props.put("aisep.crypto.master-keys", TEST_MASTER_KEYS);
        // Workers are off unless a test owns its database; contexts share the default database.
        props.put("aisep.jobs.workers-enabled", "false");
        props.put("aisep.jobs.poll-interval", "200ms");
        props.put("aisep.jobs.heartbeat-interval", "200ms");
        props.put("aisep.jobs.reaper-interval", "1h");
        props.put("aisep.jobs.lease-duration", "5s");
        props.put("aisep.jobs.retry-base-delay", "100ms");
        props.put("aisep.jobs.retry-max-delay", "500ms");
        return props;
    }

    public static void register(DynamicPropertyRegistry registry, String database) {
        register(registry, forDatabase(database));
    }

    public static void register(DynamicPropertyRegistry registry, Map<String, String> props) {
        props.forEach((key, value) -> registry.add(key, () -> value));
    }

    private static Path tempStorage() {
        try {
            return Files.createTempDirectory("aisep-storage-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
