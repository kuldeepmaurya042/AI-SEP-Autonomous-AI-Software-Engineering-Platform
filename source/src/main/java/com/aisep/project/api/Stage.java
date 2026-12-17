package com.aisep.project.api;

import com.aisep.access.api.Capability;

/**
 * Stages a project may include in its target scope (FR-PRJ-009, ISS-05). Requirements analysis
 * and the baseline are always performed (built-in Analyst, mandatory approval) and are not listed.
 */
public enum Stage {
    ARCHITECTURE(Capability.ARCHITECT),
    DEVELOPMENT(Capability.DEVELOPER),
    TESTING(Capability.TESTER),
    SECURITY_REVIEW(Capability.SECURITY_TESTER),
    DOCUMENTATION(Capability.DOCUMENTATION);

    private final Capability capability;

    Stage(Capability capability) {
        this.capability = capability;
    }

    /** The capability needed to perform the stage. */
    public Capability capability() {
        return capability;
    }
}
