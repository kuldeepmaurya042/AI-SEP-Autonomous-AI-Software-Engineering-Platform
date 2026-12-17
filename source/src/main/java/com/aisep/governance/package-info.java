/**
 * Governance of cloud AI processing: versioned disclosures, per-project opt-in scopes requested by
 * the Owner and decided by an administrator, and the {@code ContentGate} every provider call passes
 * (SRS FR-AIG-001..006, BR-50, D-02; SDD 6.3, 6.5; ADR-14).
 */
@ApplicationModule(displayName = "Governance")
@NullMarked
package com.aisep.governance;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
