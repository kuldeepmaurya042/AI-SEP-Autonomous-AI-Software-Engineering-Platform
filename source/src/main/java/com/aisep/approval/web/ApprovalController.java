package com.aisep.approval.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Checkpoint;
import com.aisep.approval.api.Decision;
import com.aisep.approval.application.ApprovalService;
import com.aisep.approval.application.DestructiveAuthorizationService;
import com.aisep.approval.application.DestructiveAuthorizationService.AuthorizationView;
import com.aisep.identity.api.AisepPrincipal;
import com.aisep.identity.api.CurrentUser;
import com.aisep.identity.api.Role;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Approvals API (SDD 13.2 "Approvals", "Admin: budgets, policies, settings"). */
@RestController
class ApprovalController {

    record ApprovalsOverview(List<ApprovalService.CheckpointStatus> checkpoints, List<ApprovalView> history) {}

    record DecisionRequest(@NotNull Decision decision, @Nullable @Size(max = 4000) String comment) {}

    record AuthorizationRequest(@NotBlank @Size(max = 64) String operation, @Nullable @Size(max = 500) String target,
            @NotBlank @Size(max = 2000) String reason) {}

    record PolicyRequest(@NotNull Boolean mandatoryAllModes) {}

    private final ApprovalService approvals;
    private final DestructiveAuthorizationService authorizations;

    ApprovalController(ApprovalService approvals, DestructiveAuthorizationService authorizations) {
        this.approvals = approvals;
        this.authorizations = authorizations;
    }

    @GetMapping("/api/v1/projects/{id}/approvals")
    @RequiresAccess(value = Operation.APPROVAL_READ, projectIdParam = "id")
    ApprovalsOverview list(@PathVariable UUID id) {
        return new ApprovalsOverview(approvals.checkpoints(id), approvals.history(id));
    }

    @PostMapping("/api/v1/approvals/{approvalId}/decision")
    @RequiresAccess(value = Operation.CHECKPOINT_DECIDE, resourceType = "approval", resourceIdParam = "approvalId")
    ApprovalView decide(@PathVariable UUID approvalId, @Valid @RequestBody DecisionRequest body) {
        AisepPrincipal me = CurrentUser.require();
        return approvals.decide(me.userId(), me.role() == Role.ADMIN, approvalId, body.decision(), body.comment());
    }

    @GetMapping("/api/v1/projects/{id}/destructive-authorizations")
    @RequiresAccess(value = Operation.APPROVAL_READ, projectIdParam = "id")
    List<AuthorizationView> authorizations(@PathVariable UUID id) {
        return authorizations.list(id);
    }

    @PostMapping("/api/v1/projects/{id}/destructive-authorizations")
    @RequiresAccess(value = Operation.DESTRUCTIVE_REQUEST, projectIdParam = "id")
    ResponseEntity<AuthorizationView> requestAuthorization(@PathVariable UUID id, @Valid @RequestBody AuthorizationRequest body) {
        Operation operation;
        try {
            operation = Operation.valueOf(body.operation());
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("OPERATION_UNKNOWN", "Unknown operation " + body.operation() + ".");
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(authorizations.request(CurrentUser.require().userId(), id, operation, body.target(), body.reason()));
    }

    @PostMapping("/api/v1/destructive-authorizations/{authorizationId}/approve")
    @RequiresAccess(value = Operation.DESTRUCTIVE_APPROVE, resourceType = "destructive-authorization",
            resourceIdParam = "authorizationId")
    AuthorizationView approve(@PathVariable UUID authorizationId) {
        return authorizations.decide(CurrentUser.require().userId(), authorizationId, true);
    }

    @PostMapping("/api/v1/destructive-authorizations/{authorizationId}/reject")
    @RequiresAccess(value = Operation.DESTRUCTIVE_APPROVE, resourceType = "destructive-authorization",
            resourceIdParam = "authorizationId")
    AuthorizationView reject(@PathVariable UUID authorizationId) {
        return authorizations.decide(CurrentUser.require().userId(), authorizationId, false);
    }

    @GetMapping("/api/v1/admin/approval-policies")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    Map<Checkpoint, Boolean> policies() {
        return approvals.policies();
    }

    @PutMapping("/api/v1/admin/approval-policies/{checkpoint}")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    Map<Checkpoint, Boolean> setPolicy(@PathVariable Checkpoint checkpoint, @Valid @RequestBody PolicyRequest body) {
        return approvals.setPolicy(CurrentUser.require().userId(), checkpoint, body.mandatoryAllModes());
    }
}
