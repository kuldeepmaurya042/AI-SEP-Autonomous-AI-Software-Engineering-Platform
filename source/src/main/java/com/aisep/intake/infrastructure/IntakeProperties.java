package com.aisep.intake.infrastructure;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * {@code aisep.intake.*} (FR-DOC-005, -008): the optional ClamAV daemon (defaults of the runtime
 * {@code malware-scanner} section), the OCR confidence threshold and the parsing sandbox's limits.
 * Upload size limits are {@code aisep.limits.upload-*} (runtime section {@code uploads}).
 */
@ConfigurationProperties("aisep.intake")
public record IntakeProperties(
        @Nullable String clamavHost,
        @DefaultValue("3310") int clamavPort,
        @DefaultValue("60s") Duration clamavTimeout,
        @DefaultValue("60") double ocrMinConfidence,
        @DefaultValue("10m") Duration parseTimeout,
        @DefaultValue("2GB") DataSize parseMemory,
        @DefaultValue("20000") int maxFragments) {}
