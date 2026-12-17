/**
 * Test management: test plans linked to the baseline, versioned test cases, tagged suites, the
 * test-assets area, sandbox test runs whose results come only from machine-readable reports, manual
 * results by people holding TESTER, AI heuristic reviews kept apart, requirement coverage and test
 * reports (SRS FR-TST-001..015, FR-SCM-020, BR-30, BR-31; SDD 11.1; ADR-13).
 */
@ApplicationModule(displayName = "Testing")
@NullMarked
package com.aisep.testing;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
