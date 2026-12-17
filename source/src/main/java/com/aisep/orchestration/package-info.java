/**
 * Orchestration: plans proposed by the Orchestrator agent and validated here, the pre-flight check,
 * the deterministic engine that schedules tasks as agent sessions, enforces checkpoints by mode,
 * pauses on blocked mandatory stages, budgets and the fix-loop limit, and writes the delivery
 * summary (SRS FR-ORC-001..016, BR-06, BR-22, BR-24; SDD 7; ADR-07).
 */
@ApplicationModule(displayName = "Orchestration")
@NullMarked
package com.aisep.orchestration;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
