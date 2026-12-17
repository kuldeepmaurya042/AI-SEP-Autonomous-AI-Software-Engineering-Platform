package com.aisep.documents.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.documents.application.DocumentService;
import com.aisep.documents.application.StalenessDetector;
import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.infrastructure.JdbcDocumentStore.FileRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.ProseRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.VersionRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.identity.api.CurrentUser;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Generated documents API (SDD 13.3 Generated documents row; FR-DGN-001..011). */
@RestController
class GeneratedDocumentController {

    record GenerateRequest(@Nullable @Size(max = 64) String type, @Nullable @Size(max = 2000) String changeNote) {}

    record SubmitRequest(@Nullable @Size(max = 5000) String comment) {}

    record ProseRequest(@Nullable @Size(max = 64) String type, @Nullable @Size(max = 300) String section, @Nullable @Size(max = 100_000) String text, @Nullable @Size(max = 200) List<String> sources,
            @Nullable UUID replacing) {}

    record FileView(UUID id, String format, String fileName, String contentType, String sha256, long sizeBytes) {}

    record Gap(String section, String records, String reason) {}

    record VersionSummary(UUID id, int versionNo, String status, int missingEvidence, @Nullable String reviewReason,
            String ownerRole, String changeNote, Instant createdAt, @Nullable Instant completedAt) {}

    record VersionView(UUID id, UUID documentId, int versionNo, String status, int missingEvidence, @Nullable String reviewReason,
            @Nullable Integer baselineNo, @Nullable String commitSha, JsonNode evidence, JsonNode adrs, JsonNode inputs,
            String renderDetail, String ownerRole, String changeNote, JsonNode formats, @Nullable UUID jobId,
            @Nullable UUID approvalId, Instant createdAt, @Nullable Instant completedAt, List<FileView> files, List<Gap> gaps) {}

    record DocumentDetail(UUID id, String type, String documentNumber, String title, int currentVersion,
            List<VersionSummary> versions) {}

    record ProseView(UUID id, String section, String text, JsonNode sources, boolean agent, Instant createdAt) {}

    private final DocumentService documents;
    private final StalenessDetector staleness;
    private final JsonMapper json;

    GeneratedDocumentController(DocumentService documents, StalenessDetector staleness, JsonMapper json) {
        this.documents = documents;
        this.staleness = staleness;
        this.json = json;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    @GetMapping("/api/v1/projects/{id}/document-types")
    @RequiresAccess(value = Operation.GENERATED_DOCUMENT_READ, projectIdParam = "id")
    List<DocumentService.TypeView> types(@PathVariable UUID id) {
        return documents.types(me());
    }

    @GetMapping("/api/v1/projects/{id}/generated-documents")
    @RequiresAccess(value = Operation.GENERATED_DOCUMENT_READ, projectIdParam = "id")
    List<DocumentService.DocumentView> list(@PathVariable UUID id) {
        staleness.check(id);
        return documents.list(id);
    }

    @PostMapping("/api/v1/projects/{id}/generated-documents")
    @RequiresAccess(value = Operation.DOCUMENT_GENERATE, projectIdParam = "id")
    ResponseEntity<DocumentService.Generation> generate(@PathVariable UUID id, @Valid @RequestBody GenerateRequest body) {
        DocumentService.Generation g = documents.generate(me(), id, body.type() == null ? "" : body.type(), body.changeNote(),
                null, null, null);
        return ResponseEntity.status(HttpStatus.ACCEPTED).header("Location", "/api/v1/jobs/" + g.jobId()).body(g);
    }

    @GetMapping("/api/v1/generated-documents/{documentId}")
    @RequiresAccess(value = Operation.GENERATED_DOCUMENT_READ, resourceType = "generated-document", resourceIdParam = "documentId")
    DocumentDetail detail(@PathVariable UUID documentId) {
        var d = documents.document(documentId);
        List<VersionSummary> versions = documents.versions(documentId).stream().map(v -> new VersionSummary(v.id(), v.versionNo(),
                v.status(), v.missingEvidence(), v.reviewReason(), v.ownerRole(), v.changeNote(), v.createdAt(), v.completedAt()))
                .toList();
        return new DocumentDetail(d.id(), d.documentType(), d.docNumber(), d.title(), d.currentVersion(), versions);
    }

    @GetMapping("/api/v1/generated-documents/{documentId}/versions/{versionNo}")
    @RequiresAccess(value = Operation.GENERATED_DOCUMENT_READ, resourceType = "generated-document", resourceIdParam = "documentId")
    VersionView version(@PathVariable UUID documentId, @PathVariable int versionNo) {
        VersionRow v = documents.version(documentId, versionNo);
        List<FileView> files = documents.files(v.id()).stream().map(f -> new FileView(f.id(), f.format(), f.fileName(),
                f.contentType(), f.sha256(), f.sizeBytes())).toList();
        List<Gap> gaps = new ArrayList<>();
        if (!"{}".equals(v.modelJson())) {
            DocumentModel model = json.readValue(v.modelJson(), DocumentModel.class);
            for (DocumentModel.Section s : model.sections()) {
                for (DocumentModel.Block b : s.blocks()) {
                    if (b instanceof DocumentModel.Unavailable u) {
                        gaps.add(new Gap(s.number() + " " + s.title(), u.title(), u.reason()));
                    }
                }
            }
        }
        return new VersionView(v.id(), v.documentId(), v.versionNo(), v.status(), v.missingEvidence(), v.reviewReason(),
                v.baselineNo(), v.commitSha(), json.readTree(v.evidenceJson()), json.readTree(v.adrJson()),
                json.readTree(v.inputsJson()), v.renderDetail(), v.ownerRole(), v.changeNote(), json.readTree(v.formatsJson()),
                v.jobId(), v.approvalId(), v.createdAt(), v.completedAt(), files, gaps);
    }

    /**
     * Downloads one file of a version by {@code format} (the first of that format) or {@code file}
     * name, or every file as a ZIP with {@code format=ZIP}. Always an attachment: generated HTML is
     * never shown inline on the application's origin.
     */
    @GetMapping("/api/v1/generated-documents/{documentId}/versions/{versionNo}/download")
    @RequiresAccess(value = Operation.GENERATED_DOCUMENT_READ, resourceType = "generated-document", resourceIdParam = "documentId")
    ResponseEntity<StreamingResponseBody> download(@PathVariable UUID documentId, @PathVariable int versionNo,
            @RequestParam(required = false) String format, @RequestParam(required = false) String file) {
        var d = documents.document(documentId);
        VersionRow v = documents.version(documentId, versionNo);
        if ("ZIP".equalsIgnoreCase(format)) {
            StreamingResponseBody body = out -> documents.zip(v.id(), out);
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                            .filename(d.docNumber() + "-v" + v.versionNo() + ".zip").build().toString())
                    .header("X-Content-Type-Options", "nosniff").body(body);
        }
        Optional<FileRow> match = documents.files(v.id()).stream()
                .filter(f -> file != null ? f.fileName().equals(file) : format != null && f.format().equalsIgnoreCase(format))
                .findFirst();
        FileRow f = match.orElseThrow(() -> new Errors.NotFound("The file"));
        StreamingResponseBody body = out -> {
            try (InputStream in = documents.open(f)) {
                in.transferTo(out);
            }
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType())).contentLength(f.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.fileName()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; sandbox")
                .body(body);
    }

    @PostMapping("/api/v1/generated-documents/{documentId}/submit")
    @RequiresAccess(value = Operation.DOCUMENT_GENERATE, resourceType = "generated-document", resourceIdParam = "documentId")
    VersionSummary submit(@PathVariable UUID documentId, @Valid @RequestBody(required = false) @Nullable SubmitRequest body) {
        VersionRow v = documents.submitForApproval(me(), documentId, body == null ? null : body.comment());
        return new VersionSummary(v.id(), v.versionNo(), v.status(), v.missingEvidence(), v.reviewReason(), v.ownerRole(),
                v.changeNote(), v.createdAt(), v.completedAt());
    }

    @GetMapping("/api/v1/projects/{id}/document-narrative")
    @RequiresAccess(value = Operation.GENERATED_DOCUMENT_READ, projectIdParam = "id")
    List<ProseView> prose(@PathVariable UUID id, @RequestParam String type) {
        return documents.prose(id, type).stream().map(this::view).toList();
    }

    @PutMapping("/api/v1/projects/{id}/document-narrative")
    @RequiresAccess(value = Operation.DOCUMENT_GENERATE, projectIdParam = "id")
    ProseView writeProse(@PathVariable UUID id, @Valid @RequestBody ProseRequest body) {
        ProseRow row = documents.writeProse(me(), id, body.type() == null ? "" : body.type(),
                new DocumentService.ProseInput(body.section() == null ? "" : body.section(), body.text() == null ? "" : body.text(),
                        body.sources() == null ? List.of() : body.sources()), null,
                new DocumentService.Replacing(body.replacing()));
        return view(row);
    }

    private ProseView view(ProseRow p) {
        return new ProseView(p.id(), p.sectionKey(), p.text(), json.readTree(p.sourcesJson()), p.agentSessionId() != null,
                p.createdAt());
    }

    @Component
    static class GeneratedDocumentResolver implements ProjectResolver {
        private final JdbcDocumentStore store;

        GeneratedDocumentResolver(JdbcDocumentStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "generated-document";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.document(UUID.fromString(resourceId)).map(JdbcDocumentStore.DocumentRow::projectId);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
