package com.aisep.access.web;

import com.aisep.access.api.AccessDecision.DenyReason;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.infrastructure.AccessEnforcementInterceptor;
import com.aisep.shared.Errors;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Capability administration (SDD 13.2 "Admin: capabilities"; FR-PRM-001..005). */
@RestController
@RequestMapping("/api/v1/admin")
class CapabilityAdminController {

    record CapabilityView(String key, String permissionFlag, String label) {
        static CapabilityView of(Capability c) {
            return new CapabilityView(c.name(), c.permissionFlag(), c.label());
        }
    }

    record GrantView(String key, String permissionFlag, String label, UUID grantedBy, Instant grantedAt) {}

    record GrantRequest(@Nullable @Size(max = 500) String reason) {}

    record RevokeRequest(@Nullable @Size(max = 500) String reason) {}

    record ChangeResult(String key, boolean held, boolean changed) {}

    private final Capabilities capabilities;

    CapabilityAdminController(Capabilities capabilities) {
        this.capabilities = capabilities;
    }

    @GetMapping("/capabilities")
    @RequiresAccess(Operation.CAPABILITY_READ)
    List<CapabilityView> registry() {
        return Arrays.stream(Capability.values()).map(CapabilityView::of).toList();
    }

    @GetMapping("/users/{id}/capabilities")
    @RequiresAccess(Operation.CAPABILITY_READ)
    List<GrantView> grants(@PathVariable UUID id) {
        return capabilities.grantsOf(id).stream()
                .map(g -> new GrantView(g.capability().name(), g.capability().permissionFlag(), g.capability().label(),
                        g.grantedBy(), g.grantedAt()))
                .toList();
    }

    @PutMapping("/users/{id}/capabilities/{capability}")
    @RequiresAccess(Operation.CAPABILITY_GRANT)
    ChangeResult grant(@PathVariable UUID id, @PathVariable String capability,
            @RequestBody(required = false) @jakarta.validation.Valid @Nullable GrantRequest body) {
        Capability c = parse(capability);
        boolean changed = capabilities.grant(actor(), id, c, body == null ? null : body.reason());
        return new ChangeResult(c.name(), true, changed);
    }

    @DeleteMapping("/users/{id}/capabilities/{capability}")
    @RequiresAccess(Operation.CAPABILITY_REVOKE)
    ChangeResult revoke(@PathVariable UUID id, @PathVariable String capability,
            @RequestBody(required = false) @jakarta.validation.Valid @Nullable RevokeRequest body) {
        Capability c = parse(capability);
        String reason = body == null || body.reason() == null ? "" : body.reason();
        boolean changed = capabilities.revoke(actor(), id, c, reason);
        return new ChangeResult(c.name(), false, changed);
    }

    private static Capability parse(String value) {
        return Capability.parse(value).orElseThrow(() -> new Errors.NotFound("The capability"));
    }

    private static UUID actor() {
        return AccessEnforcementInterceptor.currentUserId().orElseThrow(() -> new AccessDenied(DenyReason.NOT_AUTHENTICATED));
    }
}
