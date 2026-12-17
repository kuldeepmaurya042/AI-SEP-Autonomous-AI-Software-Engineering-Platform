package com.aisep.approval.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code aisep.approval.*} (FR-APR-009: destructive authorizations valid for a configurable time). */
@ConfigurationProperties("aisep.approval")
public record ApprovalProperties(@DefaultValue("24h") Duration destructiveTtl) {}
