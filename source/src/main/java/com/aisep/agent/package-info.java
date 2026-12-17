/**
 * Agent runtime: sessions, the persisted conversation, the agent loop as jobs, the tool registry
 * fed by each module's {@code ToolProvider}, the {@code ToolGuard} access check before every tool
 * call, and prompt assembly with untrusted content in delimited blocks (SRS FR-AI-007..010,
 * FR-AI-013, FR-AI-016, FR-AI-017, SEC-40..44, BR-04..06; SDD 6.3..6.5).
 */
@ApplicationModule(displayName = "Agent")
@NullMarked
package com.aisep.agent;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
