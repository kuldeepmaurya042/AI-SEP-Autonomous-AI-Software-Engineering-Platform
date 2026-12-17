package com.aisep.notification.domain;

/** Kinds of in-app notification (FR-DSH-004, FR-DOC-005, FR-AIU-005, ERR-06, ERR-09). */
public enum NotificationType {
    QUESTION_AWAITING_ANSWER("Questions awaiting your answer"),
    APPROVAL_PENDING("Approvals pending"),
    JOB_SUCCEEDED("Job finished"),
    JOB_FAILED("Job failed"),
    JOB_PAUSED("Job paused"),
    PERMISSION_CHANGED("Permission changes"),
    OPT_IN_CHANGED("Opt-in changes"),
    SECURITY_ALERT("Security alerts"),
    BUDGET_THRESHOLD("AI budget thresholds"),
    SYSTEM_ALERT("System alerts");

    private final String label;

    NotificationType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
