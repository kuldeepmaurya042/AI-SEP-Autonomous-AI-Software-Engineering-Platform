package com.aisep.release.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.identity.api.CurrentUser;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.release.application.ReleaseService;
import com.aisep.release.domain.ReleaseEvaluator.Evaluation;
import com.aisep.release.domain.ReleaseEvaluator;
import com.aisep.release.infrastructure.JdbcReleaseStore.ReleaseRow;
import com.aisep.release.infrastructure.JdbcReleaseStore;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.io.InputStream;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Release API (SDD 13.3 Release row; FR-RLS-001..005). Readiness is computed on every request; no
 * endpoint sets a project state — READY_FOR_RELEASE and RELEASED come only from the evaluation and the
 * final release approval (BR-40).
 */
@RestController
class ReleaseController {

    record PrepareRequest(@Nullable @Size(max = 300) String label) {}

    record DeviationRequest(@Nullable @Size(max = 300) String requirementKey, @Nullable @Size(max = 5000) String reason) {}

    record CriterionView(String id, String title, boolean met, String detail, List<ReleaseEvaluator.Evidence> evidence) {}

    record Readiness(String projectState, @Nullable String commitSha, boolean ready, boolean preparable,
            List<CriterionView> criteria, List<String> requiredDocuments, @Nullable ReleaseView openRelease) {}

    record StageView(String status, boolean met, JsonNode reasons, @Nullable Instant metSince, Instant evaluatedAt) {}

    record StageStatus(String projectState, List<StageView> stages) {}

    record ReleaseView(UUID id, String key, String label, String commitSha, String status, @Nullable String manifestSha256,
            @Nullable String packageSha256, @Nullable Long packageSize, String detail, @Nullable UUID approvalId, @Nullable UUID jobId,
            Instant createdAt, @Nullable Instant releasedAt, @Nullable Instant supersededAt) {
        static ReleaseView of(ReleaseRow r) {
            return new ReleaseView(r.id(), r.releaseKey(), r.versionLabel(), r.commitSha(), r.status(), r.manifestSha256(),
                    r.packageSha256(), r.packageSize(), r.detail(), r.approvalId(), r.jobId(), r.createdAt(), r.releasedAt(),
                    r.supersededAt());
        }
    }

    record ArtifactView(String kind, String name, String sha256, long sizeBytes) {}

    record ReleaseDetail(ReleaseView release, @Nullable JsonNode manifest, List<ArtifactView> artifacts) {}

    record VerificationView(UUID id, UUID runId, String commitSha, UUID guideVersionId, @Nullable String environment,
            JsonNode commands, Instant createdAt) {}

    private final ReleaseService releases;
    private final ProjectDirectory projects;
    private final ArtifactStore artifacts;
    private final JsonMapper json;

    ReleaseController(ReleaseService releases, ProjectDirectory projects, ArtifactStore artifacts, JsonMapper json) {
        this.releases = releases;
        this.projects = projects;
        this.artifacts = artifacts;
        this.json = json;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    @GetMapping("/api/v1/projects/{id}/release-readiness")
    @RequiresAccess(value = Operation.RELEASE_READ, projectIdParam = "id")
    Readiness readiness(@PathVariable UUID id) {
        Evaluation e = releases.evaluate(id);
        var p = projects.find(id).orElseThrow();
        ReleaseView open = releases.releases(id).stream().filter(r -> "PREPARING".equals(r.status()) || "CANDIDATE".equals(r.status()))
                .findFirst().map(ReleaseView::of).orElse(null);
        return new Readiness(p.state().name(), e.commitSha(), e.ready(), e.preparable(), e.results().stream()
                .map(r -> new CriterionView(r.criterion().id(), r.criterion().title(), r.met(), r.detail(), r.evidence())).toList(),
                ReleaseEvaluator.requiredDocuments(p.targetScope().stream().map(Enum::name).collect(java.util.stream.Collectors.toSet())),
                open);
    }

    @GetMapping("/api/v1/projects/{id}/stage-status")
    @RequiresAccess(value = Operation.RELEASE_READ, projectIdParam = "id")
    StageStatus stageStatus(@PathVariable UUID id) {
        return new StageStatus(projects.find(id).orElseThrow().state().name(), releases.stageStatuses(id).stream()
                .map(s -> new StageView(s.status(), s.met(), json.readTree(s.reasonsJson()), s.metSince(), s.evaluatedAt())).toList());
    }

    @PostMapping("/api/v1/projects/{id}/releases")
    @RequiresAccess(value = Operation.RELEASE_PREPARE, projectIdParam = "id")
    ResponseEntity<ReleaseView> prepare(@PathVariable UUID id, @Valid @RequestBody(required = false) @Nullable PrepareRequest body) {
        ReleaseRow r = releases.prepare(me(), id, body == null ? null : body.label());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ReleaseView.of(r));
    }

    @GetMapping("/api/v1/projects/{id}/releases")
    @RequiresAccess(value = Operation.RELEASE_READ, projectIdParam = "id")
    List<ReleaseView> list(@PathVariable UUID id) {
        return releases.releases(id).stream().map(ReleaseView::of).toList();
    }

    @GetMapping("/api/v1/releases/{releaseId}")
    @RequiresAccess(value = Operation.RELEASE_READ, resourceType = "release", resourceIdParam = "releaseId")
    ReleaseDetail detail(@PathVariable UUID releaseId) {
        ReleaseRow r = releases.release(releaseId);
        return new ReleaseDetail(ReleaseView.of(r), r.manifestJson() == null ? null : json.readTree(r.manifestJson()),
                releases.artifacts(releaseId).stream().map(a -> new ArtifactView(a.kind(), a.name(), a.sha256(), a.sizeBytes()))
                        .toList());
    }

    /** The release package (FR-RLS-005): manifest, source, build output, documents and reports in one ZIP. */
    @GetMapping("/api/v1/releases/{releaseId}/package")
    @RequiresAccess(value = Operation.RELEASE_READ, resourceType = "release", resourceIdParam = "releaseId")
    ResponseEntity<StreamingResponseBody> download(@PathVariable UUID releaseId) {
        ReleaseRow r = releases.release(releaseId);
        if (r.packagePath() == null) {
            throw new Errors.NotFound("The release package");
        }
        String path = r.packagePath();
        releases.packageDownloaded(me(), r);
        StreamingResponseBody body = out -> {
            try (InputStream in = artifacts.open(path)) {
                in.transferTo(out);
            }
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(r.releaseKey() + ".zip").build()
                        .toString())
                .header("X-Content-Type-Options", "nosniff").header("X-Checksum-SHA256", String.valueOf(r.packageSha256()))
                .body(body);
    }

    @PostMapping("/api/v1/projects/{id}/deployment-verifications")
    @RequiresAccess(value = Operation.RELEASE_PREPARE, projectIdParam = "id")
    ResponseEntity<VerificationView> verify(@PathVariable UUID id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(view(releases.verifyDeployment(me(), id)));
    }

    @GetMapping("/api/v1/projects/{id}/deployment-verifications")
    @RequiresAccess(value = Operation.RELEASE_READ, projectIdParam = "id")
    List<VerificationView> verifications(@PathVariable UUID id) {
        return releases.verifications(id).stream().map(this::view).toList();
    }

    private VerificationView view(JdbcReleaseStore.VerificationRow v) {
        return new VerificationView(v.id(), v.runId(), v.commitSha(), v.guideVersionId(), v.environment(),
                json.readTree(v.commandsJson()), v.createdAt());
    }

    @GetMapping("/api/v1/projects/{id}/release-deviations")
    @RequiresAccess(value = Operation.RELEASE_READ, projectIdParam = "id")
    List<JdbcReleaseStore.DeviationRow> deviations(@PathVariable UUID id) {
        return releases.deviations(id);
    }

    @PostMapping("/api/v1/projects/{id}/release-deviations")
    @RequiresAccess(value = Operation.RELEASE_DEVIATION_RECORD, projectIdParam = "id")
    ResponseEntity<JdbcReleaseStore.DeviationRow> recordDeviation(@PathVariable UUID id, @Valid @RequestBody DeviationRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(releases.recordDeviation(me(), id,
                body.requirementKey() == null ? "" : body.requirementKey(), body.reason() == null ? "" : body.reason()));
    }

    @PostMapping("/api/v1/release-deviations/{deviationId}/withdraw")
    @RequiresAccess(value = Operation.RELEASE_DEVIATION_RECORD, resourceType = "release-deviation", resourceIdParam = "deviationId")
    Map<String, String> withdraw(@PathVariable UUID deviationId) {
        releases.withdrawDeviation(me(), deviationId);
        return Map.of("status", "WITHDRAWN");
    }

    @Component
    static class ReleaseResolver implements ProjectResolver {
        private final JdbcReleaseStore store;

        ReleaseResolver(JdbcReleaseStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "release";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.release(UUID.fromString(resourceId)).map(ReleaseRow::projectId);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    @Component
    static class DeviationResolver implements ProjectResolver {
        private final JdbcReleaseStore store;

        DeviationResolver(JdbcReleaseStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "release-deviation";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.deviation(UUID.fromString(resourceId)).map(JdbcReleaseStore.DeviationRow::projectId);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
