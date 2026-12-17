package com.aisep.project.domain;

import static com.aisep.project.api.ProjectState.ANALYSIS;
import static com.aisep.project.api.ProjectState.ARCHIVED;
import static com.aisep.project.api.ProjectState.AWAITING_APPROVAL;
import static com.aisep.project.api.ProjectState.BASELINED;
import static com.aisep.project.api.ProjectState.BASELINE_PENDING;
import static com.aisep.project.api.ProjectState.CLARIFICATION;
import static com.aisep.project.api.ProjectState.DELIVERED_LIMITED_SCOPE;
import static com.aisep.project.api.ProjectState.DRAFT;
import static com.aisep.project.api.ProjectState.FROZEN;
import static com.aisep.project.api.ProjectState.IN_PROGRESS;
import static com.aisep.project.api.ProjectState.PAUSED_BLOCKED;
import static com.aisep.project.api.ProjectState.PAUSED_BUDGET;
import static com.aisep.project.api.ProjectState.READY_FOR_RELEASE;
import static com.aisep.project.api.ProjectState.RELEASED;

import com.aisep.project.api.ProjectState;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Allowed transitions of the project lifecycle (SRS 6.1 table). Suspension (FROZEN, ARCHIVED) is
 * possible from any active state and returns to the remembered state; it is handled by
 * {@link #canSuspend} rather than listed per state.
 */
public final class ProjectStateMachine {

    private static final Map<ProjectState, Set<ProjectState>> NEXT = new EnumMap<>(ProjectState.class);

    static {
        NEXT.put(DRAFT, EnumSet.of(ANALYSIS));
        NEXT.put(ANALYSIS, EnumSet.of(CLARIFICATION, BASELINE_PENDING));
        NEXT.put(CLARIFICATION, EnumSet.of(ANALYSIS, BASELINE_PENDING));
        NEXT.put(BASELINE_PENDING, EnumSet.of(BASELINED, CLARIFICATION));
        NEXT.put(BASELINED, EnumSet.of(IN_PROGRESS));
        NEXT.put(IN_PROGRESS, EnumSet.of(AWAITING_APPROVAL, PAUSED_BLOCKED, PAUSED_BUDGET, READY_FOR_RELEASE,
                DELIVERED_LIMITED_SCOPE));
        NEXT.put(AWAITING_APPROVAL, EnumSet.of(IN_PROGRESS, PAUSED_BLOCKED));
        NEXT.put(PAUSED_BLOCKED, EnumSet.of(IN_PROGRESS));
        NEXT.put(PAUSED_BUDGET, EnumSet.of(IN_PROGRESS));
        NEXT.put(READY_FOR_RELEASE, EnumSet.of(RELEASED, IN_PROGRESS));
        NEXT.put(RELEASED, EnumSet.of(IN_PROGRESS));
        NEXT.put(DELIVERED_LIMITED_SCOPE, EnumSet.of(IN_PROGRESS));
        NEXT.put(FROZEN, EnumSet.noneOf(ProjectState.class));
        NEXT.put(ARCHIVED, EnumSet.noneOf(ProjectState.class));
    }

    private ProjectStateMachine() {}

    /** A regular (non-suspension) transition. */
    public static boolean canMove(ProjectState from, ProjectState to) {
        return NEXT.get(from).contains(to);
    }

    /** FROZEN or ARCHIVED from an active state; ARCHIVED also from FROZEN (keeping the remembered state). */
    public static boolean canSuspend(ProjectState from, ProjectState to) {
        if (to == FROZEN) {
            return !from.suspended();
        }
        return to == ARCHIVED && from != ARCHIVED;
    }

    public static Set<ProjectState> next(ProjectState from) {
        return Set.copyOf(NEXT.get(from));
    }
}
