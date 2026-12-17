package com.aisep.jobs.infrastructure;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code aisep.jobs.*}: worker timing. Concurrency limits live in {@code aisep.limits.*}. */
@ConfigurationProperties("aisep.jobs")
public record JobsProperties(
        @DefaultValue("true") boolean workersEnabled,
        @DefaultValue("2s") Duration pollInterval,
        @DefaultValue("60s") Duration leaseDuration,
        @DefaultValue("15s") Duration heartbeatInterval,
        @DefaultValue("15s") Duration reaperInterval,
        @DefaultValue("5s") Duration retryBaseDelay,
        @DefaultValue("5m") Duration retryMaxDelay) {}
