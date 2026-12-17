package com.aisep.documents.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.jspecify.annotations.Nullable;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.approval.api.ApprovalDecided;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.approval.api.Decision;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.documents.domain.DocumentType;
import com.aisep.documents.infrastructure.JdbcDocumentStore;
import com.aisep.documents.infrastructure.JdbcDocumentStore.DocumentRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.FileRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.ProseRow;
import com.aisep.documents.infrastructure.JdbcDocumentStore.VersionRow;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobView;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;

import tools.jackson.databind.json.JsonMapper;

/**
 * Generated documents (FR-DGN-001..011): which types a person may generate, generation as a job,
 * versions and files, section narrative written from named records, and the approval of release
 * deliverables. Generation is allowed only to the capabilities the type names (FR-DGN-001); a
 * refusal is the generic 403.
 */
@Service
public class DocumentService {

    public static final String ARTIFACT_TYPE = "generated-document";
    static final int MAX_PROSE = 20_000;

    public record TypeView(String type, String abbreviation, String title, List<String> capabilities, boolean allowed,
            List<SectionView> sections, List<String> formats) {}

    public record SectionView(String key, String title, List<String> datasets, boolean prose, boolean appendix) {}

    public record DocumentView(UUID id, String type, String documentNumber, String title, int currentVersion,
            @Nullable String status, int missingEvidence, @Nullable String reviewReason, @Nullable Integer baselineNo,
            @Nullable String commitSha, @Nullable UUID jobId, java.time.Instant updatedAt) {}

    public record Generation(UUID documentId, UUID versionId, int versionNo, UUID jobId) {}

    public record ProseInput(String sectionKey, String text, List<String> sources) {}

    private final JdbcDocumentStore store;
    private final DocumentSources sources;
    private final ProjectDirectory projects;
    private final Capabilities capabilities;
    private final Approvals approvals;
    private final JobScheduler jobs;
    private final ArtifactStore artifacts;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    DocumentService(JdbcDocumentStore store, DocumentSources sources, ProjectDirectory projects, Capabilities capabilities,
            Approvals approvals, JobScheduler jobs, ArtifactStore artifacts, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.sources = sources;
        this.projects = projects;
        this.capabilities = capabilities;
        this.approvals = approvals;
        this.jobs = jobs;
        this.artifacts = artifacts;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    private Set<Capability> held(UUID userId) {
        Set<Capability> caps = capabilities.capabilitiesOf(List.of(userId)).getOrDefault(userId, Set.of());
        return caps.isEmpty() ? EnumSet.noneOf(Capability.class) : EnumSet.copyOf(caps);
    }

    /** The capability the user generates the type as; specialists before Documentation. Throws 403 when none. */
    Capability actingCapability(UUID userId, DocumentType type) {
        Set<Capability> mine = held(userId);
        return type.capabilities().stream().filter(mine::contains)
                .min(java.util.Comparator.comparing(c -> c == Capability.DOCUMENTATION ? 1 : 0))
                .orElseThrow(() -> new AccessDenied(AccessDecision.DenyReason.CAPABILITY_MISSING));
    }

    static DocumentType type(String type) {
        return TemplateService.type(type);
    }

    @Transactional(readOnly = true)
    public List<TypeView> types(UUID userId) {
        Set<Capability> mine = held(userId);
        List<TypeView> out = new ArrayList<>();
        for (DocumentType t : DocumentType.values()) {
            out.add(new TypeView(t.name(), t.abbreviation(), t.title(),
                    t.capabilities().stream().map(Capability::label).sorted().toList(),
                    t.capabilities().stream().anyMatch(mine::contains),
                    t.sections().stream().map(s -> new SectionView(s.key(), s.title(), s.datasets(), s.prose(), s.appendix()))
                            .toList(),
                    t.formats(false).stream().map(Enum::name).toList()));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<DocumentView> list(UUID projectId) {
        Map<UUID, VersionRow> current = new HashMap<>();
        store.currentVersions(projectId).forEach(v -> current.put(v.documentId(), v));
        List<DocumentView> out = new ArrayList<>();
        for (DocumentRow d : store.documents(projectId)) {
            VersionRow v = current.get(d.id());
            out.add(new DocumentView(d.id(), d.documentType(), d.docNumber(), d.title(), d.currentVersion(),
                    v == null ? null : v.status(), v == null ? 0 : v.missingEvidence(), v == null ? null : v.reviewReason(),
                    v == null ? null : v.baselineNo(), v == null ? null : v.commitSha(), v == null ? null : v.jobId(),
                    d.updatedAt()));
        }
        return out;
    }

    /**
     * Starts generating a new version (FR-DGN-006). The version is RENDERING until the job has
     * assembled the model from records and rendered every format the type defines.
     */
    @Transactional
    public Generation generate(UUID actorId, UUID projectId, String typeName, @Nullable String changeNote,
            @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        DocumentType type = type(typeName);
        Capability acting = actingCapability(actorId, type);
        ProjectSummary project = projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        java.time.Instant now = clock.instant();
        store.insertDocument(new DocumentRow(Ids.newId(), projectId, type.name(), type.documentNumber(project.key()),
                type.title(), 0, now, now));
        DocumentRow doc = store.documentForUpdate(projectId, type.name()).orElseThrow();
        if (doc.currentVersion() > 0) {
            VersionRow last = store.version(doc.id(), doc.currentVersion()).orElseThrow();
            if ("RENDERING".equals(last.status())) {
                throw new Errors.Conflict("GENERATION_RUNNING", "A version of this document is being generated.");
            }
        }
        String note = changeNote == null || changeNote.isBlank()
                ? (doc.currentVersion() == 0 ? "First version" : "Regenerated from current records") : changeNote.strip();
        if (note.length() > 500) {
            throw new Errors.BadRequest("CHANGE_NOTE_TOO_LONG", "The change note has at most 500 characters.");
        }
        int versionNo = doc.currentVersion() + 1;
        UUID versionId = Ids.newId();
        store.insertVersion(new VersionRow(versionId, doc.id(), projectId, versionNo, "RENDERING", "{}", "{}", null, null, "[]",
                "[]", 0, null, null, "[]", "", "", acting.label(), note, "[]", null, actorId, agentSessionId, now, null));
        store.setCurrentVersion(doc.id(), versionNo, now);
        JobView job = jobs.submit(JobRequest.of(DocumentGenerator.JOB_TYPE, ConcurrencyClass.SYSTEM,
                        json.writeValueAsString(Map.of("versionId", versionId.toString())))
                .forProject(projectId).requestedBy(actorId).withIdempotencyKey(idempotencyKey).withParent(parentJobId)
                .withMaxAttempts(3));
        store.setJob(versionId, job.id());
        audit.record(AuditEvent.byUser(actorId, "DOCUMENT_GENERATION_REQUESTED", projectId, Map.of("documentId",
                doc.id().toString(), "type", type.name(), "version", versionNo, "jobId", job.id().toString(), "as",
                acting.name()), AuditEvent.Outcome.SUCCESS));
        return new Generation(doc.id(), versionId, versionNo, job.id());
    }

    @Transactional(readOnly = true)
    public DocumentRow document(UUID documentId) {
        return store.document(documentId).orElseThrow(() -> new Errors.NotFound("The document"));
    }

    @Transactional(readOnly = true)
    public List<VersionRow> versions(UUID documentId) {
        document(documentId);
        return store.versions(documentId);
    }

    @Transactional(readOnly = true)
    public VersionRow version(UUID documentId, int versionNo) {
        return store.version(documentId, versionNo).orElseThrow(() -> new Errors.NotFound("The version"));
    }

    @Transactional(readOnly = true)
    public Optional<VersionRow> versionByJob(UUID jobId) {
        return store.versionByJob(jobId);
    }

    @Transactional(readOnly = true)
    public List<FileRow> files(UUID versionId) {
        return store.files(versionId);
    }

    public InputStream open(FileRow file) {
        return artifacts.open(file.storagePath());
    }

    /** Every file of a version as one ZIP (diagram files sit beside the Markdown and HTML that reference them). */
    public void zip(UUID versionId, OutputStream out) {
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (FileRow f : store.files(versionId)) {
                zip.putNextEntry(new ZipEntry(f.fileName()));
                try (InputStream in = artifacts.open(f.storagePath())) {
                    in.transferTo(zip);
                }
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Saves narrative for a section (FR-DGN-006 content editing; BR-33). Only sections that take
     * narrative accept it, and its sources must be datasets the section lists that currently hold
     * records. Narrative is never edited in place: each save is a new entry, the latest is used.
     */
    @Transactional
    public ProseRow writeProse(UUID actorId, UUID projectId, String typeName, ProseInput input, @Nullable UUID agentSessionId) {
        return writeProse(actorId, projectId, typeName, input, agentSessionId, null);
    }

    /**
     * The narrative a person's edit replaces (NFR-REL-04): {@code id} is the latest narrative of the
     * section they opened, or null when they started from none.
     */
    public record Replacing(@Nullable UUID id) {}

    /** As above; with {@code replacing}, the write is refused with 409 when the section has a newer narrative. */
    @Transactional
    public ProseRow writeProse(UUID actorId, UUID projectId, String typeName, ProseInput input, @Nullable UUID agentSessionId,
            @Nullable Replacing replacing) {
        DocumentType type = type(typeName);
        actingCapability(actorId, type);
        DocumentType.Section section = type.section(input.sectionKey() == null ? "" : input.sectionKey().strip());
        if (section == null) {
            throw new Errors.BadRequest("UNKNOWN_SECTION", "The " + type.title() + " has no section " + input.sectionKey() + ".");
        }
        if (!section.prose()) {
            throw new Errors.RuleViolation("NO_NARRATIVE", "The section \"" + section.title()
                    + "\" is built from records only and takes no narrative.");
        }
        String text = input.text() == null ? "" : input.text().strip();
        if (text.isEmpty() || text.length() > MAX_PROSE) {
            throw new Errors.BadRequest("INVALID_TEXT", "The narrative has between 1 and " + MAX_PROSE + " characters.");
        }
        List<String> named = input.sources() == null ? List.of() : input.sources().stream().map(String::strip).distinct().toList();
        if (named.isEmpty()) {
            throw new Errors.BadRequest("NO_SOURCES", "Name the records the narrative was written from: " + section.datasets() + ".");
        }
        for (String s : named) {
            if (!section.datasets().contains(s)) {
                throw new Errors.BadRequest("INVALID_SOURCE", s + " is not one of the section's records " + section.datasets() + ".");
            }
            var d = sources.dataset(projectId, s);
            if (!d.available() || d.empty()) {
                throw new Errors.RuleViolation("SOURCE_HAS_NO_RECORDS", "Narrative cannot be written from " + s
                        + ": it holds no records" + (d.unavailableReason() == null ? "." : " (" + d.unavailableReason() + ")."));
            }
        }
        if (replacing != null) {
            store.lockProse(projectId, type.name(), section.key());
            UUID latest = store.latestProse(projectId, type.name()).stream().filter(p -> p.sectionKey().equals(section.key()))
                    .map(ProseRow::id).findFirst().orElse(null);
            if (!java.util.Objects.equals(latest, replacing.id())) {
                throw new Errors.Conflict("STALE_VERSION", "The narrative of \"" + section.title()
                        + "\" was changed by someone else since you opened it. Reload it and apply your change again.");
            }
        }
        ProseRow row = new ProseRow(Ids.newId(), projectId, type.name(), section.key(), text, json.writeValueAsString(named),
                actorId, agentSessionId, clock.instant());
        store.insertProse(row);
        audit.record(AuditEvent.byUser(actorId, "DOCUMENT_NARRATIVE_SAVED", projectId, Map.of("type", type.name(), "section",
                section.key(), "sources", String.join(",", named), "length", text.length()), AuditEvent.Outcome.SUCCESS));
        return row;
    }

    @Transactional(readOnly = true)
    public List<ProseRow> prose(UUID projectId, String typeName) {
        return store.latestProse(projectId, type(typeName).name());
    }

    /** Submits the current COMPLETE version of a deliverable for the Owner's approval (FR-DGN-011). */
    @Transactional
    public VersionRow submitForApproval(UUID actorId, UUID documentId, @Nullable String comment) {
        DocumentRow d = document(documentId);
        actingCapability(actorId, DocumentType.valueOf(d.documentType()));
        VersionRow v = store.version(d.id(), d.currentVersion()).orElseThrow(() -> new Errors.NotFound("The version"));
        if (!"COMPLETE".equals(v.status())) {
            throw new Errors.RuleViolation("NOT_COMPLETE", "Only a COMPLETE version is submitted for approval; this one is "
                    + v.status() + (v.missingEvidence() > 0 ? " with " + v.missingEvidence() + " evidence gap(s)." : "."));
        }
        String summary = d.docNumber() + " v" + v.versionNo() + " — " + d.title()
                + (comment == null || comment.isBlank() ? "" : ": " + comment.strip());
        ApprovalView a = approvals.request(d.projectId(), Checkpoint.DOCUMENT_DELIVERABLE, ARTIFACT_TYPE, d.id().toString(),
                v.contentHash(), summary, actorId);
        store.setStatus(v.id(), "COMPLETE", "PENDING_APPROVAL", null);
        store.setApproval(v.id(), a.id());
        audit.record(AuditEvent.byUser(actorId, "DOCUMENT_SUBMITTED_FOR_APPROVAL", d.projectId(), Map.of("documentId",
                d.id().toString(), "version", v.versionNo(), "approvalId", a.id().toString()), AuditEvent.Outcome.SUCCESS));
        return store.version(v.id()).orElseThrow();
    }

    /** Records the Owner's decision on a submitted deliverable. */
    @ApplicationModuleListener
    void on(ApprovalDecided event) {
        if (!ARTIFACT_TYPE.equals(event.artifactType())) {
            return;
        }
        UUID documentId = UUID.fromString(event.artifactId());
        store.document(documentId).flatMap(d -> store.version(d.id(), d.currentVersion())).ifPresent(v -> {
            if (event.approvalId().equals(v.approvalId())) {
                store.setStatus(v.id(), "PENDING_APPROVAL", event.decision() == Decision.APPROVED ? "APPROVED" : "REJECTED",
                        event.comment());
            }
        });
    }
}
