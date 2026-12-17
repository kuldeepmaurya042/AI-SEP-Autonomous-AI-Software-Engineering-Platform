/**
 * AI provider integration: the provider-neutral {@code AIProvider} and the Claude adapter, the
 * gateway every model call goes through (approved model, opt-in, budget, rate limit, retries,
 * secret scrubbing, usage), approved models and prices, agent definitions with immutable versions,
 * usage and budgets (SRS FR-AI-001..020, FR-AIU-001..007; SDD 6).
 */
@ApplicationModule(displayName = "AI")
@NullMarked
package com.aisep.ai;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
