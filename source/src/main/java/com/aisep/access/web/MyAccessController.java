package com.aisep.access.web;

import com.aisep.access.api.AccessDecision.DenyReason;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.Audience;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Operation;
import com.aisep.access.api.OperationSpec;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.infrastructure.AccessEnforcementInterceptor;
import com.aisep.access.spi.SubjectDirectory;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's own capabilities and the application-level operations open to them, so the
 * UI shows only permitted actions (FR-PRM-004, FR-PRM-006). The backend still checks every request.
 */
@RestController
class MyAccessController {

    record CapabilityView(String key, String permissionFlag, String label) {}

    record MyAccess(List<CapabilityView> capabilities, List<String> operations) {}

    private final Capabilities capabilities;
    private final SubjectDirectory subjects;

    MyAccessController(Capabilities capabilities, SubjectDirectory subjects) {
        this.capabilities = capabilities;
        this.subjects = subjects;
    }

    @GetMapping("/api/v1/me/access")
    @RequiresAccess(Operation.OWN_ACCESS_READ)
    MyAccess myAccess() {
        UUID userId = AccessEnforcementInterceptor.currentUserId()
                .orElseThrow(() -> new AccessDenied(DenyReason.NOT_AUTHENTICATED));
        boolean admin = subjects.find(userId).map(SubjectDirectory.Subject::admin).orElse(false);
        List<CapabilityView> held = capabilities.grantsOf(userId).stream()
                .map(g -> new CapabilityView(g.capability().name(), g.capability().permissionFlag(), g.capability().label()))
                .toList();
        // Application-level operations only; project operations depend on the project and are
        // reported by the project views (M3).
        List<String> operations = Arrays.stream(Operation.values())
                .filter(op -> !op.spec().projectScoped())
                .filter(op -> allowed(op.spec(), admin))
                .map(Operation::name)
                .toList();
        return new MyAccess(held, operations);
    }

    private static boolean allowed(OperationSpec spec, boolean admin) {
        return spec.audience() != Audience.PUBLIC
                && (spec.audience() != Audience.ADMIN || admin)
                && spec.capabilities().isEmpty();
    }
}
