package com.aisep.jobs.api;

/** Job lifecycle states (SRS 6.5). */
public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    CANCELLED_PERMISSION,
    PAUSED_BUDGET,
    PAUSED_APPROVAL,
    PAUSED_BLOCKED,
    /** Waiting for a child job; resumed by the platform when every child has ended (D-105). */
    PAUSED_CHILD;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == CANCELLED_PERMISSION;
    }

    public boolean isPaused() {
        return this == PAUSED_BUDGET || this == PAUSED_APPROVAL || this == PAUSED_BLOCKED || this == PAUSED_CHILD;
    }
}
