package com.aisep.governance.web;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.governance.application.OptInService;
import com.aisep.governance.application.OptInService.Disclosure;
import com.aisep.governance.application.OptInService.ScopeStatus;
import com.aisep.governance.infrastructure.JdbcGovernanceStore.OptInRow;
import com.aisep.identity.api.CurrentUser;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Opt-in API (SDD 13.2 "Opt-in", "Admin: opt-ins", "Admin: images, templates, disclosures"). */
@RestController
class GovernanceController {

    record ProjectOptIns(List<ScopeStatus> scopes, Disclosure currentDisclosure) {}

    record RequestBodyDto(@NotNull Integer disclosureVersion) {}

    record ApproveBody(@NotNull Integer disclosureVersion, @Nullable @Size(max = 2000) String comment) {}

    record ReasonBody(@NotBlank @Size(max = 2000) String comment) {}

    record PublishBody(@NotBlank @Size(max = 20000) String text, @NotBlank @Size(max = 200) String providerMode) {}

    record AdminRequestView(UUID id, UUID projectId, String projectKey, String projectName, ContentScope scope, String status,
            int disclosureVersion, UUID requestedBy, Instant requestedAt, @Nullable UUID decidedBy, @Nullable Instant decidedAt,
            @Nullable String comment) {}

    private final OptInService optIns;
    private final ProjectDirectory projects;

    GovernanceController(OptInService optIns, ProjectDirectory projects) {
        this.optIns = optIns;
        this.projects = projects;
    }

    @GetMapping("/api/v1/projects/{id}/optins")
    @RequiresAccess(value = Operation.OPTIN_READ, projectIdParam = "id")
    ProjectOptIns projectOptIns(@PathVariable UUID id) {
        return new ProjectOptIns(optIns.status(id), optIns.currentDisclosure());
    }

    @PostMapping("/api/v1/projects/{id}/optins/{scope}/request")
    @RequiresAccess(value = Operation.OPTIN_REQUEST, projectIdParam = "id")
    ResponseEntity<ScopeStatus> request(@PathVariable UUID id, @PathVariable ContentScope scope,
            @Valid @RequestBody RequestBodyDto body) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(optIns.request(CurrentUser.require().userId(), id, scope, body.disclosureVersion()));
    }

    @GetMapping("/api/v1/admin/optin-requests")
    @RequiresAccess(Operation.OPTIN_DECIDE)
    List<AdminRequestView> requests(@RequestParam(required = false) @Nullable String status) {
        return optIns.requests(status == null || status.isBlank() ? null : status).stream().map(this::view).toList();
    }

    @PostMapping("/api/v1/admin/optin-requests/{optInId}/approve")
    @RequiresAccess(Operation.OPTIN_DECIDE)
    ScopeStatus approve(@PathVariable UUID optInId, @Valid @RequestBody ApproveBody body) {
        return optIns.approve(CurrentUser.require().userId(), optInId, body.disclosureVersion(), body.comment());
    }

    @PostMapping("/api/v1/admin/optin-requests/{optInId}/reject")
    @RequiresAccess(Operation.OPTIN_DECIDE)
    ScopeStatus reject(@PathVariable UUID optInId, @Valid @RequestBody ReasonBody body) {
        return optIns.reject(CurrentUser.require().userId(), optInId, body.comment());
    }

    @PostMapping("/api/v1/admin/optin-requests/{optInId}/revoke")
    @RequiresAccess(Operation.OPTIN_DECIDE)
    ScopeStatus revoke(@PathVariable UUID optInId, @Valid @RequestBody ReasonBody body) {
        return optIns.revoke(CurrentUser.require().userId(), optInId, body.comment());
    }

    @GetMapping("/api/v1/admin/disclosures")
    @RequiresAccess(Operation.OPTIN_DECIDE)
    List<Disclosure> disclosures() {
        return optIns.disclosures();
    }

    @PostMapping("/api/v1/admin/disclosures")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ResponseEntity<Disclosure> publish(@Valid @RequestBody PublishBody body) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(optIns.publish(CurrentUser.require().userId(), body.text(), body.providerMode()));
    }

    private AdminRequestView view(OptInRow r) {
        ProjectSummary p = projects.find(r.projectId()).orElse(null);
        return new AdminRequestView(r.id(), r.projectId(), p == null ? "?" : p.key(), p == null ? "?" : p.name(), r.scope(),
                r.status(), r.disclosureVersion(), r.requestedBy(), r.requestedAt(), r.decidedBy(), r.decidedAt(), r.comment());
    }
}
