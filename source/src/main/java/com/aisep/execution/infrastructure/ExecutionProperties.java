package com.aisep.execution.infrastructure;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code aisep.execution.*}: how to reach the execution host and default sandbox limits (SDD 9.1,
 * 9.2; FR-EXE-003, -004). Production uses {@code tcp://<host>:2376} with {@code tls-verify=true} and
 * a directory holding {@code ca.pem}, {@code cert.pem} and {@code key.pem}.
 */
@ConfigurationProperties("aisep.execution")
public record ExecutionProperties(
        @DefaultValue("tcp://localhost:2376") String dockerHost,
        @DefaultValue("true") boolean tlsVerify,
        @Nullable String tlsCertPath,
        @DefaultValue("1.44") String apiVersion,
        @DefaultValue("aisep-egress") String egressNetwork,
        @DefaultValue("aisep-egress-proxy") String egressProxyName,
        @DefaultValue("20MB") org.springframework.util.unit.DataSize maxLogSize,
        @DefaultValue("200MB") org.springframework.util.unit.DataSize maxReportsSize,
        @DefaultValue("5000") int maxReportEntries,
        @DefaultValue("30m") Duration expiryMargin,
        @DefaultValue("5m") Duration reaperInterval,
        @DefaultValue("2GB") org.springframework.util.unit.DataSize memory,
        @DefaultValue("2") double cpus,
        @DefaultValue("512") long pids,
        @DefaultValue("512MB") org.springframework.util.unit.DataSize tmpfs,
        @DefaultValue("20m") Duration buildTimeout,
        @DefaultValue("30m") Duration testTimeout,
        @DefaultValue("1GB") org.springframework.util.unit.DataSize maxWorkspaceSize,
        @DefaultValue("100000") int maxWorkspaceEntries,
        @DefaultValue("30s") Duration monitorInterval,
        @DefaultValue("true") boolean holdJobsWhileUnavailable) {}
