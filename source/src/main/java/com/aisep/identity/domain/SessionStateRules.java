package com.aisep.identity.domain;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.SessionState;

/**
 * Decides which step a user must complete next after proving their password: password change,
 * MFA enrolment, MFA verification, or none (SDD 5.2, FR-AUTH-013/014).
 */
public final class SessionStateRules {

    /** Who must use MFA (FR-AUTH-014). */
    public enum MfaEnforcement {
        NONE,
        ADMINS,
        ALL
    }

    private SessionStateRules() {}

    public static SessionState afterPassword(
            boolean mustChangePassword,
            boolean mfaEnabled,
            boolean mfaRequiredForUser,
            Role role,
            MfaEnforcement enforcement) {
        if (mustChangePassword) {
            return SessionState.PASSWORD_CHANGE_REQUIRED;
        }
        if (mfaEnabled) {
            return SessionState.MFA_PENDING;
        }
        boolean enforced =
                mfaRequiredForUser
                        || enforcement == MfaEnforcement.ALL
                        || (enforcement == MfaEnforcement.ADMINS && role == Role.ADMIN);
        return enforced ? SessionState.MFA_ENROLMENT_REQUIRED : SessionState.FULL;
    }
}
