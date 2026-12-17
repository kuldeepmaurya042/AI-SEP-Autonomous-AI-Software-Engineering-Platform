package com.aisep;

import java.util.Map;
import java.util.TreeMap;

/**
 * Built-in framework defaults. They have the lowest precedence, so the external {@code
 * application.yml}, environment variables and command-line arguments override every value.
 *
 * <p>Secrets are never defaulted: they are read from environment variables through placeholders.
 */
public final class ApplicationDefaults {

    private ApplicationDefaults() {}

    public static Map<String, Object> values() {
        Map<String, Object> defaults = new TreeMap<>();
        defaults.put("spring.application.name", "ai-sep");
        defaults.put("spring.main.banner-mode", "off");
        defaults.put("spring.threads.virtual.enabled", "true");

        // Persistence: schema is owned by Flyway; Hibernate only validates (DATA-02).
        defaults.put("spring.jpa.open-in-view", "false");
        // Reject request fields an endpoint does not declare (SEC-04, mass assignment).
        defaults.put("spring.jackson.deserialization.fail-on-unknown-properties", "true");
        defaults.put("spring.jpa.hibernate.ddl-auto", "validate");
        defaults.put("spring.datasource.username", "aisep_app");
        defaults.put("spring.datasource.password", "${AISEP_DB_PASSWORD:}");
        defaults.put("spring.datasource.hikari.maximum-pool-size", "20");
        defaults.put("spring.flyway.locations", "classpath:db/migration");
        defaults.put("spring.flyway.user", "aisep_owner");
        defaults.put("spring.flyway.password", "${AISEP_DB_OWNER_PASSWORD:}");
        defaults.put("spring.flyway.placeholders.appRole", "aisep_app");
        defaults.put("spring.modulith.events.jdbc.schema-initialization.enabled", "false");
        defaults.put("spring.modulith.events.republish-outstanding-events-on-restart", "true");

        // Errors: Problem Details only, never stack traces (ERR-01, ERR-14).
        defaults.put("spring.mvc.problemdetails.enabled", "true");
        defaults.put("server.error.include-stacktrace", "never");
        defaults.put("server.error.include-message", "never");
        defaults.put("server.error.whitelabel.enabled", "false");
        // The bundled UI is served by SpaResourceConfig, which adds client-side route fallback.
        defaults.put("spring.web.resources.add-mappings", "false");

        // Uploads stream to disk. The servlet refuses parts above the ceiling; the runtime per-file limit
        // (settings section "uploads", default aisep.limits.upload-file-mb) is checked by intake (FR-DOC-004).
        // The request limit is open because each upload has exactly one file part and the servlet
        // container's part-count limit still applies; IntakeService enforces the size again.
        defaults.put("spring.servlet.multipart.max-file-size", "${aisep.limits.upload-ceiling-mb:1024}MB");
        defaults.put("spring.servlet.multipart.max-request-size", "-1");
        defaults.put("spring.servlet.multipart.file-size-threshold", "0");

        // Operations (NFR-OBS-02, NFR-REL-05).
        defaults.put("management.endpoints.web.exposure.include", "health,prometheus,info");
        defaults.put("management.endpoint.health.probes.enabled", "true");
        defaults.put("management.endpoint.health.show-details", "never");
        // An unreachable execution host degrades health but keeps it 200 (SDD 16, ERR-09); readiness excludes it.
        defaults.put("management.endpoint.health.status.order", "DOWN,OUT_OF_SERVICE,DEGRADED,UP,UNKNOWN");
        // Configuring one mapping replaces Boot's defaults, so DOWN and OUT_OF_SERVICE are listed again.
        defaults.put("management.endpoint.health.status.http-mapping.DOWN", "503");
        defaults.put("management.endpoint.health.status.http-mapping.OUT_OF_SERVICE", "503");
        defaults.put("management.endpoint.health.status.http-mapping.DEGRADED", "200");
        defaults.put(
                "management.endpoint.health.group.readiness.include", "readinessState,db,storage");
        defaults.put(
                "logging.structured.format.console",
                "com.aisep.platform.infrastructure.logging.MaskingJsonLogFormatter");

        // API documentation: OpenAPI 3 from code, served to administrators by ApiDocsController at
        // /api/v1/admin/openapi.json. springdoc's own endpoint has no access declaration, so the
        // access interceptor refuses it (deny by default, SEC-01).
        defaults.put("springdoc.api-docs.path", "/api/v1/internal/springdoc");
        defaults.put("springdoc.packages-to-scan", "com.aisep");
        defaults.put("springdoc.paths-to-match", "/api/**");
        defaults.put("springdoc.show-actuator", "false");
        defaults.put("springdoc.writer-with-order-by-keys", "true");

                // Sessions in PostgreSQL; schema is managed by Flyway (SDD 5.2, ADR-12).
        defaults.put("spring.session.jdbc.initialize-schema", "never");
        defaults.put("spring.session.timeout", "${aisep.security.session-idle:30m}");
        defaults.put("server.servlet.session.timeout", "${aisep.security.session-idle:30m}");
        defaults.put("spring.mail.password", "${AISEP_SMTP_PASSWORD:}");

        // Secrets resolved from the environment (SDD 15.4).
        defaults.put("aisep.crypto.master-keys", "${AISEP_MASTER_KEYS:}");
        defaults.put("aisep.ai.anthropic-api-key", "${AISEP_ANTHROPIC_API_KEY:}");
        defaults.put("aisep.security.metrics-token", "${AISEP_METRICS_TOKEN:}");
        return defaults;
    }
}
