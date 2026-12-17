package com.aisep.platform.api;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code aisep.limits.*}: configurable capacity limits (SRS NFR-CAP-02, D-12, D-27). Defaults
 * match the agreed v1 baseline. They are the defaults of the runtime settings sections
 * {@code limits} and {@code uploads}, which administrators change without a restart (FR-CFG-002).
 * {@code upload-ceiling-mb} is fixed at startup: it is the servlet's multipart limit and the
 * highest per-file upload limit an administrator may set.
 */
@ConfigurationProperties("aisep.limits")
public record LimitsProperties(
        @DefaultValue("10") int agentSessions,
        @DefaultValue("4") int builds,
        @DefaultValue("4") int tests,
        @DefaultValue("2") int scans,
        @DefaultValue("4") int parses,
        @DefaultValue("2") int renders,
        @DefaultValue("4") int gitOperations,
        @DefaultValue("2") int systemTasks,
        @DefaultValue("50") int uploadFileMb,
        @DefaultValue("500") int uploadProjectMb,
        @DefaultValue("1024") int uploadCeilingMb) {

    public LimitsProperties {
        requirePositive("agent-sessions", agentSessions);
        requirePositive("builds", builds);
        requirePositive("tests", tests);
        requirePositive("scans", scans);
        requirePositive("parses", parses);
        requirePositive("renders", renders);
        requirePositive("git-operations", gitOperations);
        requirePositive("system-tasks", systemTasks);
        requirePositive("upload-file-mb", uploadFileMb);
        requirePositive("upload-project-mb", uploadProjectMb);
        requirePositive("upload-ceiling-mb", uploadCeilingMb);
        if (uploadFileMb > uploadCeilingMb) {
            throw new IllegalArgumentException("aisep.limits.upload-file-mb must not exceed aisep.limits.upload-ceiling-mb");
        }
    }

    private static void requirePositive(String name, int value) {
        if (value < 1) {
            throw new IllegalArgumentException("aisep.limits." + name + " must be at least 1");
        }
    }
}
