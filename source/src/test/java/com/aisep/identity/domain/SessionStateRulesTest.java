package com.aisep.identity.domain;

import static com.aisep.identity.domain.SessionStateRules.MfaEnforcement.ADMINS;
import static com.aisep.identity.domain.SessionStateRules.MfaEnforcement.ALL;
import static com.aisep.identity.domain.SessionStateRules.MfaEnforcement.NONE;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.SessionState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("FR-AUTH-014")
class SessionStateRulesTest {

    @Test
    void passwordChangeComesFirstThenMfa() {
        assertThat(SessionStateRules.afterPassword(true, true, true, Role.ADMIN, ALL)).isEqualTo(SessionState.PASSWORD_CHANGE_REQUIRED);
        assertThat(SessionStateRules.afterPassword(false, true, false, Role.USER, NONE)).isEqualTo(SessionState.MFA_PENDING);
    }

    @Test
    void enforcementDecidesWhoMustEnrol() {
        assertThat(SessionStateRules.afterPassword(false, false, false, Role.USER, NONE)).isEqualTo(SessionState.FULL);
        assertThat(SessionStateRules.afterPassword(false, false, false, Role.USER, ADMINS)).isEqualTo(SessionState.FULL);
        assertThat(SessionStateRules.afterPassword(false, false, false, Role.ADMIN, ADMINS)).isEqualTo(SessionState.MFA_ENROLMENT_REQUIRED);
        assertThat(SessionStateRules.afterPassword(false, false, false, Role.USER, ALL)).isEqualTo(SessionState.MFA_ENROLMENT_REQUIRED);
        assertThat(SessionStateRules.afterPassword(false, false, true, Role.USER, NONE)).isEqualTo(SessionState.MFA_ENROLMENT_REQUIRED);
    }
}
