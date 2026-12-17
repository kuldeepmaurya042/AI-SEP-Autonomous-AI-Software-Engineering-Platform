package com.aisep.documents.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.documents.domain.DocumentFormat;
import com.aisep.documents.domain.DocumentModel;
import com.aisep.documents.domain.DocumentType;
import com.aisep.documents.infrastructure.DocxRenderer;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.documents.infrastructure.JdbcDocumentStore.TemplateRow;
import com.aisep.documents.infrastructure.TemplateTextRenderer;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;

/**
 * Document templates (FR-DGN-004, -005): DOCX templates drive DOCX and PDF; Thymeleaf Markdown,
 * HTML and text templates drive those formats. Defaults ship in the JAR and are copied into the
 * template store on first start. An upload is validated by rendering a sample model, kept as a new
 * inactive version, previewed, and activated by an administrator; one version per type and format
 * is active, with the default (no type) as fallback.
 */
@Service
public class TemplateService {

    private static final Logger log = LoggerFactory.getLogger(TemplateService.class);
    public static final Set<DocumentFormat> TEMPLATE_FORMATS = Set.of(DocumentFormat.DOCX, DocumentFormat.MARKDOWN,
            DocumentFormat.HTML, DocumentFormat.TEXT);
    private static final Map<DocumentFormat, String> DEFAULTS = Map.of(DocumentFormat.DOCX, "default.docx",
            DocumentFormat.MARKDOWN, "default.md", DocumentFormat.HTML, "default.html", DocumentFormat.TEXT, "default.txt");

    public record TemplateFile(byte[] content, String fileName, String contentType) {}

    private final JdbcDocumentStore store;
    private final ArtifactStore artifacts;
    private final DocxRenderer docx;
    private final TemplateTextRenderer text;
    private final DocumentProperties properties;
    private final AuditRecorder audit;
    private final Clock clock;

    TemplateService(JdbcDocumentStore store, ArtifactStore artifacts, DocxRenderer docx, TemplateTextRenderer text,
            DocumentProperties properties, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.artifacts = artifacts;
        this.docx = docx;
        this.text = text;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    /** Copies the shipped default templates into the store when none is active for a format. */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void ensureDefaults() {
        for (Map.Entry<DocumentFormat, String> e : DEFAULTS.entrySet()) {
            DocumentFormat format = e.getKey();
            boolean present = store.templates().stream()
                    .anyMatch(t -> t.documentType() == null && format.name().equals(t.format()) && "ACTIVE".equals(t.status()));
            if (present) {
                continue;
            }
            byte[] content = shipped(e.getValue());
            TemplateRow row = save(null, format, content, e.getValue(), "Default template shipped with AI-SEP", null);
            store.activateTemplate(row);
            log.info("Installed the default {} document template", format);
        }
    }

    static byte[] shipped(String file) {
        try (InputStream in = new ClassPathResource("documents/templates/" + file).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("The default template " + file + " is missing from the application", e);
        }
    }

    @Transactional(readOnly = true)
    public List<TemplateRow> list() {
        return store.templates();
    }

    /** The active template bytes for a type and format (the type's own, else the default). */
    @Transactional(readOnly = true)
    public byte[] active(DocumentType type, DocumentFormat format) {
        TemplateRow t = store.activeTemplate(type.name(), format.name())
                .orElseThrow(() -> new Errors.RuleViolation("NO_TEMPLATE", "No active " + format + " template."));
        return read(t);
    }

    private byte[] read(TemplateRow t) {
        try (InputStream in = artifacts.open(t.storagePath())) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Validates and stores an uploaded template as a new, inactive version. */
    @Transactional
    public TemplateRow upload(UUID actorId, @Nullable String documentType, String format, byte[] content, String fileName,
            @Nullable String note) {
        DocumentFormat f = format(format);
        String type = documentType == null || documentType.isBlank() ? null : type(documentType).name();
        long max = properties.maxTemplateMegabytes() * 1024L * 1024L;
        if (content.length == 0 || content.length > max) {
            throw new Errors.BadRequest("TEMPLATE_SIZE", "A template has between 1 byte and " + properties.maxTemplateMegabytes()
                    + " MB.");
        }
        validate(f, content);
        TemplateRow row = save(type, f, content, fileName, note == null ? "" : note.strip(), actorId);
        audit.record(AuditEvent.byUser(actorId, "DOCUMENT_TEMPLATE_UPLOADED", null, Map.of("templateId", row.id().toString(),
                "documentType", type == null ? "*" : type, "format", f.name(), "version", row.versionNo(), "sha256", row.sha256()),
                AuditEvent.Outcome.SUCCESS));
        return row;
    }

    private TemplateRow save(@Nullable String type, DocumentFormat format, byte[] content, String fileName, String note,
            @Nullable UUID actor) {
        UUID id = Ids.newId();
        String safeName = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeName.isBlank() || safeName.length() > 100) {
            safeName = "template." + format.extension();
        }
        StoredArtifact stored = artifacts.store("templates/" + id + "/" + safeName, new ByteArrayInputStream(content),
                content.length);
        TemplateRow row = new TemplateRow(id, type, format.name(), store.nextTemplateVersion(type, format.name()),
                stored.relativePath(), stored.sha256(), stored.sizeBytes(), "INACTIVE", note, actor, clock.instant());
        store.insertTemplate(row);
        return row;
    }

    /** Renders the sample model with the template; a template that cannot render is refused. */
    void validate(DocumentFormat format, byte[] content) {
        DocumentModel sample = SampleModel.model();
        try {
            if (format == DocumentFormat.DOCX) {
                docx.validate(content);
                docx.render(content, sample, Map.of());
            } else {
                text.render(format, utf8(content), sample);
            }
        } catch (DocxRenderer.TemplateInvalid | TemplateTextRenderer.TemplateFailed e) {
            throw new Errors.BadRequest("TEMPLATE_INVALID", "The template cannot be used: " + e.getMessage());
        } catch (RuntimeException e) {
            throw new Errors.BadRequest("TEMPLATE_INVALID", "The template cannot be used: it fails to render a sample document.");
        }
    }

    private static String utf8(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            throw new Errors.BadRequest("TEMPLATE_INVALID", "A text template must be UTF-8.");
        }
    }

    @Transactional
    public TemplateRow activate(UUID actorId, UUID templateId) {
        TemplateRow t = store.template(templateId).orElseThrow(() -> new Errors.NotFound("The template"));
        store.activateTemplate(t);
        audit.record(AuditEvent.byUser(actorId, "DOCUMENT_TEMPLATE_ACTIVATED", null, Map.of("templateId", t.id().toString(),
                "documentType", t.documentType() == null ? "*" : t.documentType(), "format", t.format(), "version",
                t.versionNo()), AuditEvent.Outcome.SUCCESS));
        return store.template(templateId).orElseThrow();
    }

    /** Deactivates a type-specific template so the default applies again; a default stays active. */
    @Transactional
    public TemplateRow deactivate(UUID actorId, UUID templateId) {
        TemplateRow t = store.template(templateId).orElseThrow(() -> new Errors.NotFound("The template"));
        if (t.documentType() == null) {
            throw new Errors.RuleViolation("DEFAULT_TEMPLATE", "A default template is replaced by activating another version.");
        }
        store.deactivateTemplate(templateId);
        audit.record(AuditEvent.byUser(actorId, "DOCUMENT_TEMPLATE_DEACTIVATED", null, Map.of("templateId", t.id().toString(),
                "documentType", t.documentType(), "format", t.format(), "version", t.versionNo()), AuditEvent.Outcome.SUCCESS));
        return store.template(templateId).orElseThrow();
    }

    /** The template's original file. */
    @Transactional(readOnly = true)
    public TemplateFile download(UUID templateId) {
        TemplateRow t = store.template(templateId).orElseThrow(() -> new Errors.NotFound("The template"));
        DocumentFormat f = DocumentFormat.valueOf(t.format());
        String name = (t.documentType() == null ? "default" : t.documentType().toLowerCase(java.util.Locale.ROOT)) + "-v"
                + t.versionNo() + "." + f.extension();
        return new TemplateFile(read(t), name, f.contentType());
    }

    /** The sample document rendered with the template (FR-DGN-005 preview). */
    @Transactional(readOnly = true)
    public TemplateFile preview(UUID templateId) {
        TemplateRow t = store.template(templateId).orElseThrow(() -> new Errors.NotFound("The template"));
        DocumentFormat f = DocumentFormat.valueOf(t.format());
        byte[] content = read(t);
        byte[] out = f == DocumentFormat.DOCX ? docx.render(content, SampleModel.model(), Map.of())
                : text.render(f, utf8(content), SampleModel.model()).getBytes(StandardCharsets.UTF_8);
        return new TemplateFile(out, "preview-v" + t.versionNo() + "." + f.extension(), f.contentType());
    }

    public Optional<TemplateRow> find(UUID id) {
        return store.template(id);
    }

    static DocumentFormat format(String format) {
        try {
            DocumentFormat f = DocumentFormat.valueOf(format.strip().toUpperCase(java.util.Locale.ROOT));
            if (TEMPLATE_FORMATS.contains(f)) {
                return f;
            }
        } catch (IllegalArgumentException e) {
            // reported below
        }
        throw new Errors.BadRequest("INVALID_FORMAT", "Template formats are DOCX, MARKDOWN, HTML and TEXT.");
    }

    static DocumentType type(String type) {
        try {
            return DocumentType.valueOf(type.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_DOCUMENT_TYPE", "Unknown document type " + type + ".");
        }
    }
}
