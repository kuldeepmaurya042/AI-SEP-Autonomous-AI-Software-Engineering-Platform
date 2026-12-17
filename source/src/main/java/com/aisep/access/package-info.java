/**
 * Authorization: the agent capability registry and grants, the {@code Operation} catalogue and the
 * single {@code AccessDecisionService} used by web requests, job steps and (later) agent tool calls
 * (SRS 4.1–4.4, FR-PRM, SEC-01..04; SDD 5.3–5.5; ADR-06).
 */
@ApplicationModule(displayName = "Access")
@NullMarked
package com.aisep.access;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
