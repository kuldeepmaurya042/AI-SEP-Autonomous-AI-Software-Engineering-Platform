package com.aisep.intake.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.intake.api.DocumentFragments;
import com.aisep.intake.infrastructure.ClamAvScanner;
import com.aisep.intake.infrastructure.UploadLimits;
import com.aisep.intake.infrastructure.ContentTypeDetector;
import com.aisep.intake.infrastructure.JdbcIntakeStore;
import com.aisep.intake.infrastructure.JdbcIntakeStore.DocumentRow;
import com.aisep.intake.infrastructure.JdbcIntakeStore.FragmentRow;
import com.aisep.intake.infrastructure.JdbcIntakeStore.VersionRow;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.RateLimits;
import com.aisep.platform.api.SettingsService;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.shared.AisepException;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The intake pipeline (SDD 10.1): receive with size and quota limits, check the content signature,
 * scan, store the original unchanged with its SHA-256 as a new version, then parse in the sandbox.
 */
@Service
public class IntakeService implements DocumentFragments {

    public static final String UNSCANNED_ACK_SETTING = "intake.unscanned.acknowledged";

    public record Upload(String filename, InputStream content, @Nullable UUID documentId) {}

    /** The upload was refused by a rule; the response says why. */
    public static final class Refused extends AisepException {
        private static final long serialVersionUID = 1L;

        Refused(String code, HttpStatus status, String message) {
            super(code, status, message);
        }
    }

    private final JdbcIntakeStore store;
    private final ContentTypeDetector detector;
    private final ClamAvScanner scanner;
    private final ArtifactStore artifacts;
    private final SettingsService settings;
    private final JobScheduler jobs;
    private final UploadLimits limits;
    private final RateLimits rateLimits;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;

    IntakeService(JdbcIntakeStore store, ContentTypeDetector detector, ClamAvScanner scanner, ArtifactStore artifacts,
            SettingsService settings, JobScheduler jobs, UploadLimits limits, RateLimits rateLimits, AuditRecorder audit, TransactionTemplate tx,
            JsonMapper json, Clock clock) {
        this.store = store;
        this.detector = detector;
        this.scanner = scanner;
        this.artifacts = artifacts;
        this.settings = settings;
        this.jobs = jobs;
        this.limits = limits;
        this.rateLimits = rateLimits;
        this.audit = audit;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
    }

    public boolean unscannedAcknowledged() {
        return Boolean.TRUE.equals(settings.get(UNSCANNED_ACK_SETTING, Boolean.class, false));
    }

    public boolean scannerConfigured() {
        return scanner.configured();
    }

    public VersionRow upload(UUID actorId, UUID projectId, Upload upload) {
        rateLimits.acquireForWebRequest(RateLimits.Category.UPLOAD, actorId.toString());
        String filename = cleanFilename(upload.filename());
        String ext = extension(filename);
        if (!scanner.configured() && !unscannedAcknowledged()) {
            throw new Refused("SCANNER_NOT_ACKNOWLEDGED", HttpStatus.UNPROCESSABLE_CONTENT,
                    "No malware scanner is configured and an administrator has not accepted unscanned uploads yet.");
        }
        String incoming = "incoming/" + Ids.newId();
        long limit = limits.maxFileBytes();
        StoredArtifact received;
        try {
            received = artifacts.store(incoming, upload.content(), limit);
        } catch (Errors.PayloadTooLarge e) {
            throw new Refused("FILE_TOO_LARGE", HttpStatus.CONTENT_TOO_LARGE, "Files may be at most " + limits.maxFileMb() + " MB.");
        }
        try {
            if (store.projectBytes(projectId) + received.sizeBytes() > limits.maxProjectBytes()) {
                throw new Refused("PROJECT_QUOTA", HttpStatus.CONTENT_TOO_LARGE,
                        "The project's documents may use at most " + limits.maxProjectMb() + " MB.");
            }
            Path file = artifacts.pathFor(incoming);
            String detected;
            try {
                detected = detector.check(file, ext);
            } catch (ContentTypeDetector.Mismatch e) {
                throw new Refused("TYPE_MISMATCH", HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read the uploaded file", e);
            }
            String scanStatus = "UNSCANNED";
            String scanDetail = "No malware scanner is configured";
            if (scanner.configured()) {
                ClamAvScanner.Verdict verdict;
                try {
                    verdict = scanner.scan(file);
                } catch (IOException e) {
                    throw new Refused("SCANNER_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                            "The malware scanner is not available. Try again later.");
                }
                if (!verdict.clean()) {
                    quarantine(actorId, projectId, incoming, filename, received, verdict.detail());
                    throw new Refused("FILE_INFECTED", HttpStatus.UNPROCESSABLE_CONTENT,
                            "The file was quarantined because the malware scanner reported: " + verdict.detail());
                }
                scanStatus = "CLEAN";
                scanDetail = verdict.detail();
            }
            String finalScan = scanStatus;
            String finalDetail = scanDetail;
            return tx.execute(status -> {
                DocumentRow doc = resolveDocument(actorId, projectId, filename, upload.documentId());
                int version = store.nextVersion(doc.id());
                String path = "documents/" + projectId + "/" + doc.id() + "/v" + version + "/original." + ext;
                StoredArtifact stored;
                try (InputStream in = Files.newInputStream(file)) {
                    stored = artifacts.store(path, in, limit);
                } catch (IOException e) {
                    throw new IllegalStateException("Cannot store the original", e);
                }
                VersionRow row = new VersionRow(Ids.newId(), doc.id(), version, stored.relativePath(), stored.sha256(),
                        stored.sizeBytes(), filename, ext, detected, finalScan, finalDetail, "PENDING", null, null, actorId,
                        clock.instant());
                store.insertVersion(row);
                store.setCurrentVersion(doc.id(), version, clock.instant());
                UUID job = jobs.submit(JobRequest.of(ParseJobHandler.TYPE, ConcurrencyClass.PARSE,
                        json.writeValueAsString(Map.of("versionId", row.id().toString())))
                        .forProject(projectId).requestedBy(actorId).withMaxAttempts(2)).id();
                store.setJob(row.id(), job);
                Map<String, Object> target = new HashMap<>();
                target.put("documentId", doc.id().toString());
                target.put("version", version);
                target.put("filename", filename);
                target.put("sha256", stored.sha256());
                target.put("scan", finalScan);
                audit.record(AuditEvent.byUser(actorId, "DOCUMENT_UPLOADED", projectId, target, AuditEvent.Outcome.SUCCESS));
                return store.version(row.id()).orElseThrow();
            });
        } finally {
            artifacts.deleteMutable(incoming);
        }
    }

    /** Requirements typed as Markdown (FR-DOC-001): stored as a version and as one text fragment. */
    public VersionRow submitText(UUID actorId, UUID projectId, String title, String markdown, @Nullable UUID documentId) {
        rateLimits.acquireForWebRequest(RateLimits.Category.UPLOAD, actorId.toString());
        String name = cleanFilename(title.endsWith(".md") ? title : title + ".md");
        byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limits.maxFileBytes()) {
            throw new Refused("FILE_TOO_LARGE", HttpStatus.CONTENT_TOO_LARGE, "The text is too long.");
        }
        if (store.projectBytes(projectId) + bytes.length > limits.maxProjectBytes()) {
            throw new Refused("PROJECT_QUOTA", HttpStatus.CONTENT_TOO_LARGE, "The project's documents are over quota.");
        }
        return tx.execute(status -> {
            DocumentRow doc = resolveDocument(actorId, projectId, name, documentId);
            int version = store.nextVersion(doc.id());
            StoredArtifact stored = artifacts.store("documents/" + projectId + "/" + doc.id() + "/v" + version + "/original.md",
                    new ByteArrayInputStream(bytes), bytes.length);
            VersionRow row = new VersionRow(Ids.newId(), doc.id(), version, stored.relativePath(), stored.sha256(),
                    stored.sizeBytes(), name, "md", "text/markdown", "NOT_APPLICABLE", "Typed in AI-SEP", "OK", null, null,
                    actorId, clock.instant());
            store.insertVersion(row);
            store.setCurrentVersion(doc.id(), version, clock.instant());
            store.insertFragment(new FragmentRow(Ids.newId(), row.id(), 1, "TEXT", markdown,
                    json.writeValueAsString(Map.of("section", name)), null, false, false));
            audit.record(AuditEvent.byUser(actorId, "DOCUMENT_TEXT_SUBMITTED", projectId,
                    Map.of("documentId", doc.id().toString(), "version", version, "sha256", stored.sha256()),
                    AuditEvent.Outcome.SUCCESS));
            return store.version(row.id()).orElseThrow();
        });
    }

    private DocumentRow resolveDocument(UUID actorId, UUID projectId, String filename, @Nullable UUID documentId) {
        if (documentId != null) {
            DocumentRow doc = store.lock(documentId).filter(d -> d.projectId().equals(projectId))
                    .orElseThrow(() -> new Errors.NotFound("The document"));
            return doc;
        }
        return store.lockByName(projectId, filename).orElseGet(() -> {
            UUID id = Ids.newId();
            store.insertDocument(id, projectId, filename, actorId, clock.instant());
            return store.lock(id).orElseThrow();
        });
    }

    private void quarantine(UUID actorId, UUID projectId, String incoming, String filename, StoredArtifact received, String signature) {
        String path = "quarantine/" + projectId + "/" + Ids.newId() + "-" + filename.replaceAll("[^A-Za-z0-9._-]", "_");
        try (InputStream in = artifacts.open(incoming)) {
            artifacts.store(path, in, received.sizeBytes());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot quarantine the file", e);
        }
        audit.recordIndependently(AuditEvent.byUser(actorId, "DOCUMENT_INFECTED", projectId,
                Map.of("filename", filename, "signature", signature, "sha256", received.sha256(), "quarantinePath", path),
                AuditEvent.Outcome.DENIED));
    }

    // Reading (FR-DOC-013) ---------------------------------------------------------------------------

    public List<DocumentRow> documents(UUID projectId) {
        return store.documents(projectId);
    }

    public DocumentRow document(UUID documentId) {
        return store.find(documentId).orElseThrow(() -> new Errors.NotFound("The document"));
    }

    public List<VersionRow> versions(UUID documentId) {
        return store.versions(documentId);
    }

    public VersionRow version(UUID documentId, int versionNo) {
        return store.version(documentId, versionNo).orElseThrow(() -> new Errors.NotFound("The version"));
    }

    public InputStream original(VersionRow version) {
        return artifacts.open(version.storagePath());
    }

    public List<FragmentRow> fragments(UUID versionId) {
        return store.fragments(versionId);
    }

    /** Extracted text with a reference line before each fragment. */
    public String text(UUID versionId) {
        StringBuilder sb = new StringBuilder();
        for (FragmentRow f : store.fragments(versionId)) {
            sb.append("--- ").append(f.kind().toLowerCase(Locale.ROOT)).append(' ').append(f.sourceRefJson());
            if (f.ocrConfidence() != null) {
                sb.append(" confidence=").append(f.ocrConfidence()).append(f.lowConfidence() ? " LOW" : "");
            }
            if (f.partial()) {
                sb.append(" PARTIAL");
            }
            sb.append('\n').append(f.content()).append("\n\n");
        }
        return sb.toString();
    }

    @Override
    public List<Fragment> currentFragments(UUID projectId) {
        List<Fragment> result = new ArrayList<>();
        for (DocumentRow d : store.documents(projectId)) {
            store.version(d.id(), d.currentVersion()).ifPresent(v -> {
                for (FragmentRow f : store.fragments(v.id())) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> ref = json.readValue(f.sourceRefJson(), Map.class);
                    result.add(new Fragment(d.id(), d.logicalName(), v.versionNo(), f.seq(), f.kind(), f.content(), ref,
                            f.ocrConfidence(), f.lowConfidence(), f.partial()));
                }
            });
        }
        return result;
    }

    static String cleanFilename(@Nullable String raw) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || name.length() > 255 || name.startsWith(".")) {
            throw new Errors.BadRequest("FILENAME_INVALID", "Give the file a name of up to 255 characters.");
        }
        return name;
    }

    static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        String ext = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!ContentTypeDetector.EXTENSIONS.contains(ext)) {
            throw new Refused("TYPE_NOT_ACCEPTED", HttpStatus.UNPROCESSABLE_CONTENT,
                    "Accepted types: PDF, DOCX, DOC, XLSX, XLS, CSV, TXT, MD, PPTX, PPT, RTF, ODT, ODS, PNG, JPEG, TIFF.");
        }
        return ext;
    }
}
