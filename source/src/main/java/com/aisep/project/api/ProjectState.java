package com.aisep.project.api;

import java.util.EnumSet;
import java.util.Set;

/**
 * Project lifecycle states (SRS 6.1). Stage-complete statuses (DEVELOPMENT_COMPLETE …) are recorded
 * separately per stage, never as the project state (spec §20). FROZEN and ARCHIVED suspend the
 * project and remember the state to return to.
 */
public enum ProjectState {
    DRAFT,
    ANALYSIS,
    CLARIFICATION,
    BASELINE_PENDING,
    BASELINED,
    IN_PROGRESS,
    AWAITING_APPROVAL,
    PAUSED_BLOCKED,
    PAUSED_BUDGET,
    FROZEN,
    READY_FOR_RELEASE,
    RELEASED,
    DELIVERED_LIMITED_SCOPE,
    ARCHIVED;

    /** States before the requirement baseline is approved. */
    public static final Set<ProjectState> PRE_BASELINE = EnumSet.of(DRAFT, ANALYSIS, CLARIFICATION, BASELINE_PENDING);

    /** States in which an approved baseline exists and the project is not suspended. */
    public static final Set<ProjectState> POST_BASELINE = EnumSet.of(BASELINED, IN_PROGRESS, AWAITING_APPROVAL,
            PAUSED_BLOCKED, PAUSED_BUDGET, READY_FOR_RELEASE, RELEASED, DELIVERED_LIMITED_SCOPE);

    public boolean suspended() {
        return this == FROZEN || this == ARCHIVED;
    }
}
