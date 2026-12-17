/**
 * Release management (SDD 11.4; FR-RLS-001..005, REL-01..15, BR-40..42): evaluation of every release
 * criterion with evidence, stage-complete statuses tracked separately, READY_FOR_RELEASE computed and
 * never set by a person, release candidates with manifest and package, and RELEASED only with the
 * final release approval.
 */
@ApplicationModule(displayName = "Release")
@NullMarked
package com.aisep.release;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
