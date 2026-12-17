package com.aisep.testing.domain;

import java.util.Set;

/** Test categories of spec §14 (FR-TST-003). */
public enum TestCategory {
    POSITIVE, NEGATIVE, BOUNDARY, API, INTEGRATION, E2E, REGRESSION,
    PERFORMANCE, LOAD, STRESS, ENDURANCE, SCALABILITY, RELIABILITY, RECOVERY, COMPATIBILITY, USABILITY;

    private static final Set<TestCategory> NON_FUNCTIONAL = Set.of(PERFORMANCE, LOAD, STRESS, ENDURANCE, SCALABILITY,
            RELIABILITY, RECOVERY, COMPATIBILITY, USABILITY);

    public boolean nonFunctional() {
        return NON_FUNCTIONAL.contains(this);
    }

    /** Categories measured against a numeric target from a non-functional requirement (FR-TST-007). */
    public boolean measured() {
        return this == PERFORMANCE || this == LOAD || this == STRESS || this == ENDURANCE || this == SCALABILITY;
    }
}
