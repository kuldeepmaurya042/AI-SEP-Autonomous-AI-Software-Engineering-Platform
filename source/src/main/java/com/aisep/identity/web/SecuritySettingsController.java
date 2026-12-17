package com.aisep.identity.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.identity.api.CurrentUser;
import com.aisep.identity.application.SecuritySettings;
import com.aisep.identity.domain.SessionStateRules.MfaEnforcement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin security settings (FR-AUTH-014). */
@RestController
@RequestMapping("/api/v1/admin/security")
class SecuritySettingsController {

    record MfaPolicy(@NotNull MfaEnforcement enforcement) {}

    private final SecuritySettings settings;

    SecuritySettingsController(SecuritySettings settings) {
        this.settings = settings;
    }

    @GetMapping("/mfa-enforcement")
    @RequiresAccess(Operation.SECURITY_SETTINGS)
    MfaPolicy get() {
        return new MfaPolicy(settings.mfaEnforcement());
    }

    @PutMapping("/mfa-enforcement")
    @RequiresAccess(Operation.SECURITY_SETTINGS)
    MfaPolicy put(@Valid @RequestBody MfaPolicy body) {
        return new MfaPolicy(settings.setMfaEnforcement(CurrentUser.require().userId(), body.enforcement()));
    }
}
