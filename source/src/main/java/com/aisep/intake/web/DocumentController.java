package com.aisep.intake.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.CurrentUser;
import com.aisep.intake.application.IntakeService;
import com.aisep.intake.infrastructure.JdbcIntakeStore.DocumentRow;
import com.aisep.intake.infrastructure.JdbcIntakeStore.FragmentRow;
import com.aisep.intake.infrastructure.JdbcIntakeStore.VersionRow;
import com.aisep.intake.infrastructure.JdbcIntakeStore;
import com.aisep.platform.api.SettingsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

/** Document intake API (SDD 13.2 "Documents"). */
@RestController
class DocumentController {

    record DocumentView(UUID id, UUID projectId, String logicalName, int currentVersion, Instant createdAt, Instant updatedAt,
            @Nullable VersionView current) {}

    record VersionView(UUID id, UUID documentId, int versionNo, String originalFilename, String extension, String detectedType,
            String sha256, long sizeBytes, String scanStatus, @Nullable String scanDetail, String parseStatus,
            @Nullable String parseDetail, @Nullable UUID jobId, UUID uploadedBy, Instant createdAt) {}

    record FragmentView(int seq, String kind, String content, Map<String, Object> ref, @Nullable Double confidence,
            boolean lowConfidence, boolean partial) {}

    record TextRequest(@NotBlank @Size(max = 200) String title, @NotNull @Size(max = 2_000_000) String markdown,
            @Nullable UUID documentId) {}

    record ScannerStatus(boolean configured, boolean unscannedAcknowledged) {}

    record ScannerAck(boolean unscannedAcknowledged) {}

    private final IntakeService intake;
    private final SettingsService settings;
    private final AuditRecorder audit;
    private final JsonMapper json;

    DocumentController(IntakeService intake, SettingsService settings, AuditRecorder audit, JsonMapper json) {
        this.intake = intake;
        this.settings = settings;
        this.audit = audit;
        this.json = json;
    }

    @PostMapping(value = "/api/v1/projects/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresAccess(value = Operation.DOCUMENT_UPLOAD, projectIdParam = "id")
    ResponseEntity<VersionView> upload(@PathVariable UUID id, @RequestPart("file") MultipartFile file,
            @RequestParam(name = "documentId", required = false) @Nullable UUID documentId) throws IOException {
        try (InputStream in = file.getInputStream()) {
            VersionRow v = intake.upload(CurrentUser.require().userId(), id,
                    new IntakeService.Upload(file.getOriginalFilename(), in, documentId));
            return ResponseEntity.status(HttpStatus.CREATED).body(view(v));
        }
    }

    @PostMapping("/api/v1/projects/{id}/documents/text")
    @RequiresAccess(value = Operation.DOCUMENT_UPLOAD, projectIdParam = "id")
    ResponseEntity<VersionView> text(@PathVariable UUID id, @Valid @RequestBody TextRequest body) {
        VersionRow v = intake.submitText(CurrentUser.require().userId(), id, body.title(), body.markdown(), body.documentId());
        return ResponseEntity.status(HttpStatus.CREATED).body(view(v));
    }

    @GetMapping("/api/v1/projects/{id}/documents")
    @RequiresAccess(value = Operation.DOCUMENT_READ, projectIdParam = "id")
    List<DocumentView> list(@PathVariable UUID id) {
        return intake.documents(id).stream().map(this::view).toList();
    }

    @GetMapping("/api/v1/documents/{docId}")
    @RequiresAccess(value = Operation.DOCUMENT_READ, resourceType = "document", resourceIdParam = "docId")
    DocumentView get(@PathVariable UUID docId) {
        return view(intake.document(docId));
    }

    @GetMapping("/api/v1/documents/{docId}/versions")
    @RequiresAccess(value = Operation.DOCUMENT_READ, resourceType = "document", resourceIdParam = "docId")
    List<VersionView> versions(@PathVariable UUID docId) {
        return intake.versions(docId).stream().map(DocumentController::view).toList();
    }

    @GetMapping("/api/v1/documents/{docId}/versions/{v}/original")
    @RequiresAccess(value = Operation.DOCUMENT_READ, resourceType = "document", resourceIdParam = "docId")
    ResponseEntity<InputStreamResource> original(@PathVariable UUID docId, @PathVariable int v) {
        VersionRow version = intake.version(docId, v);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(version.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(version.originalFilename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox")
                .header("X-Checksum-SHA256", version.sha256())
                .body(new InputStreamResource(intake.original(version)));
    }

    @GetMapping(value = "/api/v1/documents/{docId}/versions/{v}/text", produces = MediaType.TEXT_PLAIN_VALUE)
    @RequiresAccess(value = Operation.DOCUMENT_READ, resourceType = "document", resourceIdParam = "docId")
    ResponseEntity<String> extracted(@PathVariable UUID docId, @PathVariable int v) {
        VersionRow version = intake.version(docId, v);
        return ResponseEntity.ok().contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("document-" + docId + "-v" + v + ".txt").build().toString())
                .header("X-Content-Type-Options", "nosniff").body(intake.text(version.id()));
    }

    @GetMapping("/api/v1/documents/{docId}/versions/{v}/fragments")
    @RequiresAccess(value = Operation.DOCUMENT_READ, resourceType = "document", resourceIdParam = "docId")
    List<FragmentView> fragments(@PathVariable UUID docId, @PathVariable int v) {
        VersionRow version = intake.version(docId, v);
        return intake.fragments(version.id()).stream().map(this::view).toList();
    }

    // Administration -------------------------------------------------------------------------------

    @GetMapping("/api/v1/admin/intake/scanner")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ScannerStatus scanner() {
        return new ScannerStatus(intake.scannerConfigured(), intake.unscannedAcknowledged());
    }

    @PutMapping("/api/v1/admin/intake/scanner")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ScannerStatus acknowledge(@Valid @RequestBody ScannerAck body) {
        UUID actor = CurrentUser.require().userId();
        boolean old = intake.unscannedAcknowledged();
        settings.put(IntakeService.UNSCANNED_ACK_SETTING, body.unscannedAcknowledged(), actor);
        audit.record(AuditEvent.byUser(actor, "UNSCANNED_UPLOADS_ACKNOWLEDGED", null,
                Map.of("old", old, "new", body.unscannedAcknowledged()), AuditEvent.Outcome.SUCCESS));
        return scanner();
    }

    private DocumentView view(DocumentRow d) {
        VersionView current = intake.versions(d.id()).stream().filter(v -> v.versionNo() == d.currentVersion()).findFirst()
                .map(DocumentController::view).orElse(null);
        return new DocumentView(d.id(), d.projectId(), d.logicalName(), d.currentVersion(), d.createdAt(), d.updatedAt(), current);
    }

    private static VersionView view(VersionRow v) {
        return new VersionView(v.id(), v.documentId(), v.versionNo(), v.originalFilename(), v.extension(), v.detectedType(),
                v.sha256(), v.sizeBytes(), v.scanStatus(), v.scanDetail(), v.parseStatus(), v.parseDetail(), v.jobId(),
                v.uploadedBy(), v.createdAt());
    }

    @SuppressWarnings("unchecked")
    private FragmentView view(FragmentRow f) {
        return new FragmentView(f.seq(), f.kind(), f.content(), json.readValue(f.sourceRefJson(), Map.class), f.ocrConfidence(),
                f.lowConfidence(), f.partial());
    }

    /** Server-side project resolution for documents (SEC-02). */
    @Component
    static class DocumentResolver implements ProjectResolver {
        private final JdbcIntakeStore store;

        DocumentResolver(JdbcIntakeStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "document";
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
