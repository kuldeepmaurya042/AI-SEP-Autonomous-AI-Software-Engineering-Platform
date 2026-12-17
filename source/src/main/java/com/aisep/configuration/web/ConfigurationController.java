package com.aisep.configuration.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.configuration.application.IntegrationService;
import com.aisep.configuration.application.KeyRotationService;
import com.aisep.identity.api.CurrentUser;
import com.aisep.platform.api.RuntimeSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runtime settings and integrations for administrators (FR-CFG-002, FR-CFG-003). Every change and
 * every connection test is audited; secrets are accepted but never returned.
 */
@RestController
class ConfigurationController {

    record SettingsUpdate(@NotNull @PositiveOrZero Long version, @NotNull @Size(max = 50) Map<String, @Nullable Object> values) {}

    private final RuntimeSettings settings;
    private final IntegrationService integrations;
    private final AuditRecorder audit;
    private final KeyRotationService keys;

    ConfigurationController(RuntimeSettings settings, IntegrationService integrations, AuditRecorder audit, KeyRotationService keys) {
        this.settings = settings;
        this.integrations = integrations;
        this.audit = audit;
        this.keys = keys;
    }

    /** Stored credentials by key version (SEC-22). */
    @GetMapping("/api/v1/admin/security/key-rotation")
    @RequiresAccess(Operation.SECURITY_SETTINGS)
    KeyRotationService.Status keyRotation() {
        return keys.status();
    }

    /** Re-encrypts every stored credential with the newest master key (SEC-22). */
    @PostMapping("/api/v1/admin/security/key-rotation")
    @RequiresAccess(Operation.SECURITY_SETTINGS)
    KeyRotationService.Status reencrypt() {
        return keys.reencryptAll(CurrentUser.require().userId());
    }

    @GetMapping("/api/v1/admin/settings")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    List<RuntimeSettings.SectionView> settings() {
        return settings.describe();
    }

    @PutMapping("/api/v1/admin/settings/{section}")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    RuntimeSettings.SectionView update(@PathVariable String section, @Valid @RequestBody SettingsUpdate body) {
        UUID actor = CurrentUser.require().userId();
        RuntimeSettings.Change change = settings.update(section, body.values(), body.version(), actor);
        if (!change.isEmpty()) {
            Map<String, Object> target = new HashMap<>();
            target.put("section", section);
            target.put("version", change.section().version());
            target.put("before", nonNull(change.before()));
            target.put("after", nonNull(change.after()));
            target.put("secretsChanged", change.secretsChanged());
            audit.record(AuditEvent.byUser(actor, "SETTINGS_CHANGED", null, target, AuditEvent.Outcome.SUCCESS));
        }
        return change.section();
    }

    @GetMapping("/api/v1/admin/integrations")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    List<IntegrationService.Integration> integrations() {
        return integrations.list();
    }

    @PostMapping("/api/v1/admin/integrations/{name}/test")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    IntegrationService.Integration test(@PathVariable String name) {
        return integrations.test(name, CurrentUser.require().userId());
    }

    private static Map<String, Object> nonNull(Map<String, @Nullable Object> values) {
        Map<String, Object> out = new HashMap<>();
        values.forEach((k, v) -> out.put(k, v == null ? "" : v));
        return out;
    }
}
