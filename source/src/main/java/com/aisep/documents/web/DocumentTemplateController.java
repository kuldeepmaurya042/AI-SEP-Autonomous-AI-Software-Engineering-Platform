package com.aisep.documents.web;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.documents.application.TemplateService;
import com.aisep.documents.infrastructure.JdbcDocumentStore.TemplateRow;
import com.aisep.identity.api.CurrentUser;
import com.aisep.shared.Errors;
import com.aisep.platform.api.RateLimits;

/** Document template administration (FR-DGN-005): upload, versions, preview, activation. */
@RestController
class DocumentTemplateController {

    /** A template version without its storage location. */
    record TemplateView(UUID id, @Nullable String documentType, String format, int versionNo, String sha256, long sizeBytes,
            String status, String note, @Nullable UUID uploadedBy, java.time.Instant createdAt) {
        static TemplateView of(TemplateRow t) {
            return new TemplateView(t.id(), t.documentType(), t.format(), t.versionNo(), t.sha256(), t.sizeBytes(), t.status(),
                    t.note(), t.uploadedBy(), t.createdAt());
        }
    }

    private final TemplateService templates;
    private final RateLimits rateLimits;

    DocumentTemplateController(TemplateService templates, RateLimits rateLimits) {
        this.rateLimits = rateLimits;
        this.templates = templates;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    @GetMapping("/api/v1/admin/document-templates")
    @RequiresAccess(Operation.DOCUMENT_TEMPLATE_MANAGE)
    List<TemplateView> list() {
        return templates.list().stream().map(TemplateView::of).toList();
    }

    @PostMapping(value = "/api/v1/admin/document-templates", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresAccess(Operation.DOCUMENT_TEMPLATE_MANAGE)
    ResponseEntity<TemplateView> upload(@RequestPart("file") MultipartFile file, @RequestParam String format,
            @RequestParam(required = false) @Nullable String documentType, @RequestParam(required = false) @Nullable String note)
            throws IOException {
        rateLimits.acquire(RateLimits.Category.UPLOAD, me().toString());
        byte[] content;
        try (InputStream in = file.getInputStream()) {
            content = in.readNBytes(101 * 1024 * 1024);
        }
        String name = file.getOriginalFilename() == null ? "template" : file.getOriginalFilename();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(TemplateView.of(templates.upload(me(), documentType, format, content, name, note)));
    }

    @PostMapping("/api/v1/admin/document-templates/{templateId}/activate")
    @RequiresAccess(Operation.DOCUMENT_TEMPLATE_MANAGE)
    TemplateView activate(@PathVariable UUID templateId) {
        return TemplateView.of(templates.activate(me(), templateId));
    }

    @PostMapping("/api/v1/admin/document-templates/{templateId}/deactivate")
    @RequiresAccess(Operation.DOCUMENT_TEMPLATE_MANAGE)
    TemplateView deactivate(@PathVariable UUID templateId) {
        return TemplateView.of(templates.deactivate(me(), templateId));
    }

    @GetMapping("/api/v1/admin/document-templates/{templateId}/{what}")
    @RequiresAccess(Operation.DOCUMENT_TEMPLATE_MANAGE)
    ResponseEntity<byte[]> file(@PathVariable UUID templateId, @PathVariable String what) {
        TemplateService.TemplateFile f = switch (what) {
            case "download" -> templates.download(templateId);
            case "preview" -> templates.preview(templateId);
            default -> throw new Errors.NotFound("The resource");
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.fileName()).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(f.content());
    }
}
