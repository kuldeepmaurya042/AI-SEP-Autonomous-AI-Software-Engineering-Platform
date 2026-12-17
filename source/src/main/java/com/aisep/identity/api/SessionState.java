package com.aisep.identity.api;

/**
 * What an authenticated session may do. Only {@code FULL} reaches the application; the other
 * states allow just the step needed to reach {@code FULL} (SDD 5.2).
 */
public enum SessionState {
    PASSWORD_CHANGE_REQUIRED,
    MFA_ENROLMENT_REQUIRED,
    MFA_PENDING,
    FULL;

    /** Spring Security authority carried by sessions in this state. */
    public String authority() {
        return "STATE_" + name();
    }
}
