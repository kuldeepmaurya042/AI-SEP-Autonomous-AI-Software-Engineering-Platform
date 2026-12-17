/**
 * Append-only audit log protected by database grants, an update/delete trigger and a SHA-256 hash
 * chain (FR-AUD-001..005, SDD ADR-15).
 */
@ApplicationModule(displayName = "Audit")
@NullMarked
package com.aisep.audit;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
