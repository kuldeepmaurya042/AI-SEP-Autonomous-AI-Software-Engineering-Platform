package com.aisep.identity.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.domain.SessionStateRules.MfaEnforcement;
import com.aisep.platform.api.SettingsService;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Organization-wide security settings an administrator changes at run time: MFA enforcement for
 * nobody, administrators or everyone (FR-AUTH-014). Users the rule newly covers must enrol at
 * their next sign-in.
 */
@Service
public class SecuritySettings {

    private final SettingsService settings;
    private final AuthenticationService authentication;
    private final AuditRecorder audit;

    SecuritySettings(SettingsService settings, AuthenticationService authentication, AuditRecorder audit) {
        this.settings = settings;
        this.authentication = authentication;
        this.audit = audit;
    }

    public MfaEnforcement mfaEnforcement() {
        return authentication.mfaEnforcement();
    }

    @Transactional
    public MfaEnforcement setMfaEnforcement(UUID actorId, MfaEnforcement value) {
        MfaEnforcement old = authentication.mfaEnforcement();
        if (old != value) {
            settings.put(AuthenticationService.MFA_ENFORCEMENT_SETTING, value.name(), actorId);
            audit.record(AuditEvent.byUser(actorId, "MFA_ENFORCEMENT_CHANGED", null,
                    Map.of("old", old.name(), "new", value.name()), AuditEvent.Outcome.SUCCESS));
        }
        return value;
    }
}
