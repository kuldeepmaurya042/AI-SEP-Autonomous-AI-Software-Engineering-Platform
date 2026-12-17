package com.aisep.defects.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.defects.application.DefectExporter;
import com.aisep.defects.application.DefectService;
import com.aisep.defects.domain.IssueLifecycle.Acting;
import com.aisep.defects.infrastructure.JdbcDefectStore.DefectRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.Filter;
import com.aisep.defects.infrastructure.JdbcDefectStore.LinkRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.RequestRow;
import com.aisep.defects.infrastructure.JdbcDefectStore;
import com.aisep.identity.api.CurrentUser;
import com.aisep.project.api.ProjectDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Defect API (SDD 13.3, Defects row; FR-DEF-001..007). */
@RestController
class DefectController {

    record UpdateRequest(@Nullable @Size(max = 300) String title, @Nullable @Size(max = 100_000) String description, @Nullable @Size(max = 64) String severity,
            @Nullable @Size(max = 100_000) String stepsToReproduce, @Nullable @Size(max = 100_000) String expected, @Nullable @Size(max = 100_000) String actual, @Nullable @Size(max = 10_000) String environment) {}

    record TransitionRequest(@Size(max = 64) String to, @Nullable @Size(max = 5000) String comment, @Nullable UUID assigneeId, @Nullable @Size(max = 300) String fixCommit,
            @Nullable UUID executionId) {}

    record DecisionRequest(boolean approve, @Nullable @Size(max = 5000) String comment) {}

    record LinkRequest(@Size(max = 64) String type, @Size(max = 300) String target) {}

    record TransitionView(UUID id, @Nullable String from, String to, @Nullable UUID actorId, String actorKind,
            @Nullable String agentRole, @Nullable UUID agentSessionId, String comment, JsonNode evidence, Instant at) {}

    record RetestCandidate(UUID id, String caseKey, String status, String label, String environment, Instant executedAt) {}

    record DefectDetail(DefectRow defect, List<LinkRow> links, List<TransitionView> history, List<RequestRow> requests,
            List<Map<String, Object>> available, List<RetestCandidate> retestCandidates) {}

    private final DefectService defects;
    private final DefectExporter exporter;
    private final ProjectDirectory projects;
    private final JsonMapper json;

    DefectController(DefectService defects, DefectExporter exporter, ProjectDirectory projects, JsonMapper json) {
        this.defects = defects;
        this.exporter = exporter;
        this.projects = projects;
        this.json = json;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    private static Filter filter(@Nullable List<String> status, @Nullable List<String> severity, @Nullable UUID assignee,
            @Nullable String q) {
        return new Filter(status == null || status.isEmpty() ? null : status, severity == null || severity.isEmpty() ? null : severity,
                assignee, q == null || q.isBlank() ? null : q.strip());
    }

    @GetMapping("/api/v1/projects/{id}/defects")
    @RequiresAccess(value = Operation.DEFECT_READ, projectIdParam = "id")
    List<DefectRow> list(@PathVariable UUID id, @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) List<String> severity, @RequestParam(required = false) UUID assignee,
            @RequestParam(required = false) String q) {
        return defects.list(id, filter(status, severity, assignee, q));
    }

    @PostMapping("/api/v1/projects/{id}/defects")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.DEFECT_RAISE, projectIdParam = "id")
    DefectRow create(@PathVariable UUID id, @Valid @RequestBody DefectService.NewDefect body) {
        return defects.create(me(), Acting.HUMAN, id, body, null, null);
    }

    @GetMapping("/api/v1/projects/{id}/defects/export")
    @RequiresAccess(value = Operation.DEFECT_READ, projectIdParam = "id")
    ResponseEntity<byte[]> export(@PathVariable UUID id, @RequestParam String format,
            @RequestParam(required = false) List<String> status, @RequestParam(required = false) List<String> severity,
            @RequestParam(required = false) UUID assignee, @RequestParam(required = false) String q) {
        String key = projects.find(id).orElseThrow().key();
        DefectExporter.Export e = exporter.export(id, key, filter(status, severity, assignee, q), format);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(e.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(e.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(e.bytes());
    }

    @GetMapping("/api/v1/defects/{defectId}")
    @RequiresAccess(value = Operation.DEFECT_READ, resourceType = "defect", resourceIdParam = "defectId")
    ResponseEntity<DefectDetail> detail(@PathVariable UUID defectId) {
        DefectDetail detail = detailOf(defectId);
        return ResponseEntity.ok().eTag(com.aisep.shared.IfMatch.etag(detail.defect().version())).body(detail);
    }

    private DefectDetail detailOf(UUID defectId) {
        DefectRow d = defects.defect(defectId);
        List<TransitionView> history = defects.history(defectId).stream().map(t -> new TransitionView(t.id(), t.fromStatus(),
                t.toStatus(), t.actorId(), t.actorKind(), t.agentRole(), t.agentSessionId(), t.comment(),
                json.readTree(t.evidenceJson()), t.at())).toList();
        List<RetestCandidate> candidates = defects.retestCandidates(d).stream().map(e -> new RetestCandidate(e.id(), e.caseKey(),
                e.status(), e.label(), e.environment(), e.executedAt())).toList();
        return new DefectDetail(d, defects.links(defectId), history, defects.requests(defectId), defects.available(me(), d),
                candidates);
    }

    @PatchMapping("/api/v1/defects/{defectId}")
    @RequiresAccess(value = Operation.DEFECT_RAISE, resourceType = "defect", resourceIdParam = "defectId")
    ResponseEntity<DefectRow> update(@PathVariable UUID defectId,
            @RequestHeader(name = "If-Match", required = false) @Nullable String ifMatch,
            @Valid @RequestBody UpdateRequest body) {
        DefectRow saved = defects.update(me(), defectId, com.aisep.shared.IfMatch.version(ifMatch), body.title(),
                body.description(), body.severity(), body.stepsToReproduce(), body.expected(), body.actual(), body.environment());
        return ResponseEntity.ok().eTag(com.aisep.shared.IfMatch.etag(saved.version())).body(saved);
    }

    /** Access per transition is decided by the lifecycle; DEFECT_READ is only the first gate. */
    @PostMapping("/api/v1/defects/{defectId}/transitions")
    @RequiresAccess(value = Operation.DEFECT_READ, resourceType = "defect", resourceIdParam = "defectId")
    DefectService.Outcome transition(@PathVariable UUID defectId, @Valid @RequestBody TransitionRequest body) {
        return defects.transition(me(), Acting.HUMAN, defectId, body.to(), new DefectService.TransitionInput(body.comment(),
                body.assigneeId(), body.fixCommit(), body.executionId()), null, null);
    }

    @PostMapping("/api/v1/defects/{defectId}/owner-request/decision")
    @RequiresAccess(value = Operation.DEFECT_OWNER_DECIDE, resourceType = "defect", resourceIdParam = "defectId")
    DefectService.Outcome decide(@PathVariable UUID defectId, @Valid @RequestBody DecisionRequest body) {
        return defects.decideRequest(me(), defectId, body.approve(), body.comment());
    }

    @PostMapping("/api/v1/defects/{defectId}/links")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.DEFECT_READ, resourceType = "defect", resourceIdParam = "defectId")
    List<LinkRow> link(@PathVariable UUID defectId, @Valid @RequestBody LinkRequest body) {
        defects.addLink(me(), defectId, body.type(), body.target());
        return defects.links(defectId);
    }

    @Component
    static class DefectResolver implements ProjectResolver {
        private final JdbcDefectStore store;

        DefectResolver(JdbcDefectStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "defect";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.projectOf(UUID.fromString(resourceId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
