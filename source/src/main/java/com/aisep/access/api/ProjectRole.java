package com.aisep.access.api;

/** Roles a user holds within one project (SRS 4.2), ordered from most to least privileged. */
public enum ProjectRole {
    OWNER,
    CONTRIBUTOR,
    VIEWER;

    /** True when this role is at least as privileged as {@code required}. */
    public boolean atLeast(ProjectRole required) {
        return ordinal() <= required.ordinal();
    }
}
