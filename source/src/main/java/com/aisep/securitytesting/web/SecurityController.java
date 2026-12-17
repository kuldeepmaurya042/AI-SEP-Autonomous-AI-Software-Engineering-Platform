package com.aisep.securitytesting.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.defects.api.IssueHistory;
import com.aisep.identity.api.CurrentUser;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.securitytesting.application.FindingService;
import com.aisep.securitytesting.application.ScanService;
import com.aisep.securitytesting.application.ScopeService;
import com.aisep.securitytesting.application.SecurityReportService;
import com.aisep.securitytesting.application.SonarQubeImport;
import com.aisep.securitytesting.application.ThreatModelService;
import com.aisep.securitytesting.domain.ThreatModel;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.FindingRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.RequestRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.SonarQubeClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Security testing API (SDD 13.3; FR-SCN-001..008). */
@RestController
class SecurityController {

    record ScanRequest(@Size(max = 64) String tool, @Nullable @Size(max = 300) String target) {}

    record ReviewRequest(@Size(max = 64) String category, @Size(max = 300) String title, @Size(max = 100_000) String description, @Size(max = 64) String severity, @Nullable Integer cwe,
            @Nullable @Size(max = 300) String file, @Nullable Integer line) {}

    record ConfirmRequest(@Nullable @Size(max = 5000) String toolFinding, @Nullable UUID runId, @Nullable UUID executionId,
            @Nullable @Size(max = 100_000) String reproduction) {}

    record TransitionRequest(@Size(max = 64) String to, @Nullable @Size(max = 5000) String comment, @Nullable UUID assigneeId, @Nullable @Size(max = 300) String fixCommit,
            @Nullable UUID scanId, @Nullable UUID runId, @Nullable UUID executionId) {}

    record DecisionRequest(boolean approve, @Nullable @Size(max = 5000) String comment) {}

    record ThreatModelRequest(@Size(max = 200) List<ThreatModel.@jakarta.validation.Valid Component> components, @Nullable @Size(max = 2000) String changeNote) {}

    record SonarSettings(@Nullable @Size(max = 2000) String baseUrl, @Nullable @Size(max = 4096) String token) {}

    record FindingView(UUID id, String key, String title, String description, @Nullable Integer cwe, String severity, String status,
            String tool, String ruleId, JsonNode location, String confirmation, @Nullable String reviewCategory,
            @Nullable UUID originScanId, @Nullable UUID lastSeenScanId, JsonNode evidence, @Nullable UUID assigneeId,
            @Nullable String fixCommit, @Nullable Instant fixedAt, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt,
            Instant updatedAt) {}

    record ScanView(UUID id, String tool, String targetLabel, @Nullable UUID sandboxRunId, String purpose, String status,
            @Nullable JsonNode summary, UUID requestedBy, @Nullable UUID agentSessionId, Instant createdAt,
            @Nullable Instant ingestedAt) {}

    record FindingDetail(FindingView finding, List<IssueHistory.Entry> history, List<RequestRow> requests,
            List<Map<String, Object>> available) {}

    private final ScopeService scopes;
    private final ScanService scans;
    private final SonarQubeImport sonarImport;
    private final SonarQubeClient sonar;
    private final FindingService findings;
    private final ThreatModelService threats;
    private final SecurityReportService reports;
    private final JdbcSecurityStore store;
    private final ProjectDirectory projects;
    private final JsonMapper json;

    SecurityController(ScopeService scopes, ScanService scans, SonarQubeImport sonarImport, SonarQubeClient sonar,
            FindingService findings, ThreatModelService threats, SecurityReportService reports, JdbcSecurityStore store,
            ProjectDirectory projects, JsonMapper json) {
        this.scopes = scopes;
        this.scans = scans;
        this.sonarImport = sonarImport;
        this.sonar = sonar;
        this.findings = findings;
        this.threats = threats;
        this.reports = reports;
        this.store = store;
        this.projects = projects;
        this.json = json;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    private FindingView view(FindingRow f) {
        return new FindingView(f.id(), f.findingKey(), f.title(), f.description(), f.cwe(), f.severity(), f.status(), f.tool(),
                f.ruleId(), json.readTree(f.locationJson()), f.confirmation(), f.reviewCategory(), f.originScanId(),
                f.lastSeenScanId(), json.readTree(f.evidenceJson()), f.assigneeId(), f.fixCommit(), f.fixedAt(), f.createdBy(),
                f.agentSessionId(), f.createdAt(), f.updatedAt());
    }

    private ScanView view(JdbcSecurityStore.ScanRow s) {
        return new ScanView(s.id(), s.tool(), s.targetLabel(), s.sandboxRunId(), s.purpose(), s.status(),
                s.summaryJson() == null ? null : json.readTree(s.summaryJson()), s.requestedBy(), s.agentSessionId(), s.createdAt(),
                s.ingestedAt());
    }

    // Scopes -----------------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/security/scopes")
    @RequiresAccess(value = Operation.SECURITY_READ, projectIdParam = "id")
    List<ScopeService.ScopeView> scopes(@PathVariable UUID id) {
        return scopes.scopes(id);
    }

    @PostMapping("/api/v1/projects/{id}/security/scopes")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.SCAN_SANDBOX_TARGET, projectIdParam = "id")
    ScopeService.ScopeView propose(@PathVariable UUID id, @Valid @RequestBody ScopeService.ScopeInput body) {
        return scopes.propose(me(), id, body, null);
    }

    @PostMapping("/api/v1/security/scopes/{scopeId}/confirm")
    @RequiresAccess(value = Operation.SCAN_SANDBOX_TARGET, resourceType = "security-scope", resourceIdParam = "scopeId")
    ScopeService.ScopeView confirm(@PathVariable UUID scopeId) {
        return scopes.confirm(me(), scopeId);
    }

    // Scans ------------------------------------------------------------------------------------------

    @PostMapping("/api/v1/projects/{id}/security/scans")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresAccess(value = Operation.SCAN_SANDBOX_TARGET, projectIdParam = "id")
    ScanService.ScanStarted scan(@PathVariable UUID id, @Valid @RequestBody ScanRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) @Nullable String idempotencyKey) {
        if ("SONARQUBE".equalsIgnoreCase(body.tool() == null ? "" : body.tool().strip())) {
            return sonarImport.importIssues(me(), null, id, body.target(), null);
        }
        return scans.startSandboxScan(me(), null, id, body.tool(), body.target(), null, null, idempotencyKey);
    }

    @GetMapping("/api/v1/projects/{id}/security/scans")
    @RequiresAccess(value = Operation.SECURITY_READ, projectIdParam = "id")
    List<ScanView> scans(@PathVariable UUID id) {
        return store.scans(id).stream().map(this::view).toList();
    }

    // Findings ---------------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/security/findings")
    @RequiresAccess(value = Operation.SECURITY_READ, projectIdParam = "id")
    List<FindingView> findings(@PathVariable UUID id, @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) List<String> severity, @RequestParam(required = false) String tool,
            @RequestParam(required = false) String confirmation, @RequestParam(required = false) String q) {
        return findings.list(id, new JdbcSecurityStore.Filter(status == null || status.isEmpty() ? null : status,
                severity == null || severity.isEmpty() ? null : severity, tool == null || tool.isBlank() ? null : tool,
                confirmation == null || confirmation.isBlank() ? null : confirmation, q)).stream().map(this::view).toList();
    }

    @PostMapping("/api/v1/projects/{id}/security/review-findings")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.SECURITY_REVIEW, projectIdParam = "id")
    FindingView review(@PathVariable UUID id, @Valid @RequestBody ReviewRequest body) {
        return view(findings.submitReview(FindingService.Actor.human(me()), id, body.category(), body.title(), body.description(),
                body.severity(), body.cwe(), body.file(), body.line()));
    }

    @GetMapping("/api/v1/security/findings/{findingId}")
    @RequiresAccess(value = Operation.SECURITY_READ, resourceType = "security-finding", resourceIdParam = "findingId")
    FindingDetail finding(@PathVariable UUID findingId) {
        FindingRow f = findings.finding(findingId);
        return new FindingDetail(view(f), findings.history(findingId), findings.requests(findingId), findings.available(me(), f));
    }

    /** Access per transition is decided by the lifecycle; SECURITY_READ is only the first gate. */
    @PostMapping("/api/v1/security/findings/{findingId}/transitions")
    @RequiresAccess(value = Operation.SECURITY_READ, resourceType = "security-finding", resourceIdParam = "findingId")
    FindingService.Outcome transition(@PathVariable UUID findingId, @Valid @RequestBody TransitionRequest body) {
        return findings.transition(FindingService.Actor.human(me()), findingId, body.to(), new FindingService.TransitionInput(
                body.comment(), body.assigneeId(), body.fixCommit(), body.scanId(), body.runId(), body.executionId()));
    }

    @PostMapping("/api/v1/security/findings/{findingId}/confirm")
    @RequiresAccess(value = Operation.SECURITY_REVIEW, resourceType = "security-finding", resourceIdParam = "findingId")
    FindingView confirmFinding(@PathVariable UUID findingId, @Valid @RequestBody ConfirmRequest body) {
        return view(findings.confirm(FindingService.Actor.human(me()), findingId, body.toolFinding(), body.runId(),
                body.executionId(), body.reproduction()));
    }

    @PostMapping("/api/v1/security/findings/{findingId}/owner-request/decision")
    @RequiresAccess(value = Operation.DEFECT_OWNER_DECIDE, resourceType = "security-finding", resourceIdParam = "findingId")
    FindingService.Outcome decide(@PathVariable UUID findingId, @Valid @RequestBody DecisionRequest body) {
        return findings.decideRequest(me(), findingId, body.approve(), body.comment());
    }

    @PostMapping("/api/v1/security/findings/{findingId}/defect")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.DEFECT_RAISE, resourceType = "security-finding", resourceIdParam = "findingId")
    Map<String, String> raiseDefect(@PathVariable UUID findingId) {
        return Map.of("defectKey", findings.raiseDefect(FindingService.Actor.human(me()), findingId));
    }

    // Threat model and report ------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/security/threat-model")
    @RequiresAccess(value = Operation.SECURITY_READ, projectIdParam = "id")
    ResponseEntity<Map<String, Object>> threatModel(@PathVariable UUID id) {
        return threats.latest(id).map(m -> ResponseEntity.ok(Map.<String, Object>of("version", m.versionNo(), "model",
                json.readTree(m.modelJson()), "changeNote", m.changeNote(), "createdBy", m.createdBy(), "createdAt", m.createdAt())))
                .orElse(ResponseEntity.noContent().build());
    }

    @PostMapping("/api/v1/projects/{id}/security/threat-model")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.THREAT_MODEL, projectIdParam = "id")
    Map<String, Object> saveThreatModel(@PathVariable UUID id, @Valid @RequestBody ThreatModelRequest body) {
        var saved = threats.submit(me(), id, new ThreatModel(body.components()), body.changeNote(), null);
        return Map.of("version", saved.versionNo());
    }

    @GetMapping("/api/v1/projects/{id}/security/report")
    @RequiresAccess(value = Operation.SECURITY_READ, projectIdParam = "id")
    ResponseEntity<?> report(@PathVariable UUID id, @RequestParam(required = false) String format) {
        if ("md".equals(format)) {
            var p = projects.find(id).orElseThrow();
            byte[] body = reports.markdown(id, p.name()).getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/markdown; charset=UTF-8"))
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                            .filename(p.key() + "-security-assessment.md").build().toString()).body(body);
        }
        return ResponseEntity.ok(reports.report(id));
    }

    // Administrator: SonarQube server --------------------------------------------------------------

    @GetMapping("/api/v1/admin/security/sonarqube")
    @RequiresAccess(Operation.SECURITY_SETTINGS)
    SonarQubeClient.View sonarSettings() {
        return sonar.view();
    }

    @PutMapping("/api/v1/admin/security/sonarqube")
    @RequiresAccess(Operation.SECURITY_SETTINGS)
    SonarQubeClient.View saveSonarSettings(@Valid @RequestBody SonarSettings body) {
        sonar.save(body.baseUrl(), body.token(), me());
        return sonar.view();
    }

    @Component
    static class FindingResolver implements ProjectResolver {
        private final JdbcSecurityStore store;

        FindingResolver(JdbcSecurityStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "security-finding";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.projectOfFinding(UUID.fromString(resourceId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    @Component
    static class ScopeResolver implements ProjectResolver {
        private final JdbcSecurityStore store;

        ScopeResolver(JdbcSecurityStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "security-scope";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.projectOfScope(UUID.fromString(resourceId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
