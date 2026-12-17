package com.aisep.requirements.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.requirements.api.ArchitectureChangeRequested;
import com.aisep.requirements.api.ArchitectureChangeResolved;
import com.aisep.requirements.api.ArchitectureQuery;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.requirements.domain.ArchitectureArtifactType;
import com.aisep.requirements.domain.BasisClassification;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.AdrRow;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.ArtifactVersion;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.ChangeRequestRow;
import com.aisep.requirements.infrastructure.JdbcArchitectureStore.DiagramRow;
import com.aisep.shared.Errors;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Architect's deliverables (FR-AGT-001..003, -011) and the change-request path that keeps a
 * Developer from changing the approved architecture silently (FR-AGT-004, BR-24). Every write is a
 * new immutable version recording the baseline and session it was made from.
 */
@Service
public class ArchitectureService implements ArchitectureQuery {

    /** One statement of an artifact with how it is grounded. */
    public record Basis(String statement, BasisClassification classification, List<String> requirementKeys) {}

    private static final Pattern KEY = Pattern.compile("[A-Z]{1,6}-\\d{1,6}");
    private static final Pattern DIAGRAM_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,59}");

    private final JdbcArchitectureStore store;
    private final BaselineQuery baselines;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final Clock clock;

    ArchitectureService(JdbcArchitectureStore store, BaselineQuery baselines, AccessDecisions access, AuditRecorder audit,
            ApplicationEventPublisher events, JsonMapper json, Clock clock) {
        this.store = store;
        this.baselines = baselines;
        this.access = access;
        this.audit = audit;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    private BaselineQuery.ApprovedBaseline baseline(UUID projectId) {
        return baselines.approved(projectId).orElseThrow(() -> new Errors.RuleViolation("NO_BASELINE",
                "Architecture work starts from the approved requirements baseline; there is none yet."));
    }

    private static String text(@Nullable String s, String field, int max) {
        String v = s == null ? "" : s.strip();
        if (v.isEmpty() || v.length() > max) {
            throw new Errors.BadRequest("INVALID_" + field.toUpperCase(Locale.ROOT), "Give " + field + " of 1 to " + max + " characters.");
        }
        return v;
    }

    private static List<String> keys(List<String> keys, Set<String> known, String where) {
        List<String> out = new ArrayList<>(new LinkedHashSet<>(keys));
        for (String k : out) {
            if (!KEY.matcher(k).matches() || !known.contains(k)) {
                throw new Errors.BadRequest("UNKNOWN_REQUIREMENT", where + " refers to " + k
                        + ", which is not a requirement of the approved baseline.");
            }
        }
        return out;
    }

    /** Adds a version of a design artifact (ARCHITECTURE_RUN). Confirmed statements must cite baseline requirements. */
    @Transactional
    public int submitArtifact(UUID actorId, UUID projectId, @Nullable UUID sessionId, ArchitectureArtifactType type,
            String title, String content, List<Basis> basis, @Nullable String changeNote) {
        access.require(AccessRequest.of(actorId, Operation.ARCHITECTURE_RUN, projectId));
        BaselineQuery.ApprovedBaseline b = baseline(projectId);
        Set<String> known = new java.util.HashSet<>();
        b.requirements().forEach(r -> known.add(r.key()));
        String t = text(title, "a title", 300);
        String c = text(content, "the content", 200_000);
        if (basis == null || basis.isEmpty()) {
            throw new Errors.BadRequest("BASIS_REQUIRED", "List the statements the artifact rests on, each classified as a "
                    + "confirmed requirement, assumption, constraint or unresolved decision.");
        }
        Set<String> cited = new LinkedHashSet<>();
        List<Map<String, Object>> stored = new ArrayList<>();
        for (Basis item : basis) {
            String statement = text(item.statement(), "each statement", 2000);
            if (item.classification() == null) {
                throw new Errors.BadRequest("CLASSIFICATION_REQUIRED", "Classify \"" + statement + "\".");
            }
            List<String> refs = keys(item.requirementKeys() == null ? List.of() : item.requirementKeys(), known,
                    "\"" + statement + "\"");
            if (item.classification() == BasisClassification.CONFIRMED_REQUIREMENT && refs.isEmpty()) {
                throw new Errors.BadRequest("REQUIREMENT_REFERENCE_REQUIRED",
                        "A confirmed requirement must cite the baseline requirement it comes from: \"" + statement + "\".");
            }
            cited.addAll(refs);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("statement", statement);
            m.put("classification", item.classification().name());
            m.put("requirementKeys", refs);
            stored.add(m);
        }
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("baselineId", b.id().toString());
        inputs.put("baselineNo", b.baselineNo());
        inputs.put("baselineHash", b.contentHash());
        inputs.put("requirementKeys", cited);
        if (sessionId != null) {
            inputs.put("agentSessionId", sessionId.toString());
        }
        int version = store.addArtifactVersion(projectId, type.name(), t, c, json.writeValueAsString(stored),
                json.writeValueAsString(inputs), changeNote == null ? "" : changeNote.strip(), actorId, sessionId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "ARCHITECTURE_ARTIFACT_SUBMITTED", projectId,
                Map.of("artifactType", type.name(), "version", version), AuditEvent.Outcome.SUCCESS));
        return version;
    }

    /** Adds a version of a diagram in PlantUML or Mermaid source. */
    @Transactional
    public int submitDiagram(UUID actorId, UUID projectId, @Nullable UUID sessionId, String key, String title, String format,
            String source, @Nullable ArchitectureArtifactType artifactType) {
        access.require(AccessRequest.of(actorId, Operation.ARCHITECTURE_RUN, projectId));
        baseline(projectId);
        if (key == null || !DIAGRAM_KEY.matcher(key).matches()) {
            throw new Errors.BadRequest("INVALID_DIAGRAM_KEY", "A diagram key is 1 to 60 lowercase letters, digits or dashes.");
        }
        String src = text(source, "the diagram source", 100_000);
        String f = format == null ? "" : format.toUpperCase(Locale.ROOT);
        switch (f) {
            case "PLANTUML" -> {
                if (!src.contains("@startuml") || !src.contains("@enduml")) {
                    throw new Errors.BadRequest("INVALID_DIAGRAM", "PlantUML source must be enclosed in @startuml … @enduml.");
                }
            }
            case "MERMAID" -> {
                String first = src.lines().map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("%%")).findFirst().orElse("");
                if (!first.matches("(?i)(graph|flowchart|sequenceDiagram|classDiagram|erDiagram|stateDiagram(-v2)?|C4Context|C4Container|C4Component|C4Deployment|gantt|journey|mindmap|architecture-beta)\\b.*")) {
                    throw new Errors.BadRequest("INVALID_DIAGRAM", "Mermaid source must start with a diagram type such as flowchart or sequenceDiagram.");
                }
            }
            default -> throw new Errors.BadRequest("INVALID_FORMAT", "Diagrams are PLANTUML or MERMAID source.");
        }
        int version = store.addDiagram(projectId, key, artifactType == null ? null : artifactType.name(),
                text(title, "a title", 300), f, src, actorId, sessionId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "ARCHITECTURE_DIAGRAM_SUBMITTED", projectId,
                Map.of("diagramKey", key, "version", version), AuditEvent.Outcome.SUCCESS));
        return version;
    }

    /** Records an ADR (new key when {@code key} is null) as a new version (FR-AGT-003). Returns the key. */
    @Transactional
    public String submitAdr(UUID actorId, UUID projectId, @Nullable UUID sessionId, @Nullable String key, String title,
            String status, String context, String decision, String alternatives, String consequences,
            @Nullable String supersedes, List<String> requirementKeys) {
        access.require(AccessRequest.of(actorId, Operation.ARCHITECTURE_RUN, projectId));
        BaselineQuery.ApprovedBaseline b = baseline(projectId);
        Set<String> known = new java.util.HashSet<>();
        b.requirements().forEach(r -> known.add(r.key()));
        String s = status == null ? "" : status.toUpperCase(Locale.ROOT);
        if (!Set.of("PROPOSED", "ACCEPTED", "SUPERSEDED", "DEPRECATED", "REJECTED").contains(s)) {
            throw new Errors.BadRequest("INVALID_STATUS", "An ADR status is PROPOSED, ACCEPTED, SUPERSEDED, DEPRECATED or REJECTED.");
        }
        String k = key;
        if (k == null || k.isBlank()) {
            k = "ADR-%03d".formatted(store.nextAdrNumber(projectId));
        } else if (store.currentAdr(projectId, k).isEmpty()) {
            throw new Errors.BadRequest("UNKNOWN_ADR", k + " does not exist; leave the key empty to record a new ADR.");
        }
        if (supersedes != null && !supersedes.isBlank() && store.currentAdr(projectId, supersedes).isEmpty()) {
            throw new Errors.BadRequest("UNKNOWN_ADR", "The superseded ADR " + supersedes + " does not exist.");
        }
        List<String> refs = keys(requirementKeys == null ? List.of() : requirementKeys, known, k);
        store.addAdr(projectId, k, text(title, "a title", 300), s, text(context, "the context", 20_000),
                text(decision, "the decision", 20_000), text(alternatives, "the alternatives", 20_000),
                text(consequences, "the consequences", 20_000), supersedes == null || supersedes.isBlank() ? null : supersedes,
                json.writeValueAsString(refs), actorId, sessionId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "ADR_RECORDED", projectId, Map.of("adr", k, "status", s), AuditEvent.Outcome.SUCCESS));
        return k;
    }

    /**
     * A Developer's request to change the approved architecture (FR-AGT-004, BR-24). Nothing in the
     * architecture changes; the Architect assesses it.
     */
    @Transactional
    public String proposeChange(UUID actorId, UUID projectId, @Nullable UUID sessionId, String title, String description,
            List<ArchitectureArtifactType> affected) {
        access.require(AccessRequest.of(actorId, Operation.DEVELOPER_RUN, projectId));
        String key = store.nextChangeRequestKey(projectId);
        String t = text(title, "a title", 300);
        String d = text(description, "the description", 20_000);
        store.insertChangeRequest(UUID.randomUUID(), projectId, key, t, d,
                json.writeValueAsString(affected == null ? List.of() : affected.stream().map(Enum::name).toList()), actorId,
                sessionId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "ARCHITECTURE_CHANGE_REQUESTED", projectId, Map.of("acr", key),
                AuditEvent.Outcome.SUCCESS));
        events.publishEvent(new ArchitectureChangeRequested(projectId, key, t, d, actorId));
        return key;
    }

    /** The Architect's answer to a change request. */
    @Transactional
    public void resolveChange(UUID actorId, UUID projectId, String key, boolean accepted, String resolution) {
        access.require(AccessRequest.of(actorId, Operation.ARCHITECTURE_RUN, projectId));
        String r = text(resolution, "the resolution", 20_000);
        if (!store.resolveChangeRequest(projectId, key, accepted ? "ACCEPTED" : "REJECTED", r, actorId, clock.instant())) {
            throw new Errors.Conflict("NOT_OPEN", key + " is not an open architecture change request of this project.");
        }
        audit.record(AuditEvent.byUser(actorId, "ARCHITECTURE_CHANGE_RESOLVED", projectId,
                Map.of("acr", key, "accepted", accepted), AuditEvent.Outcome.SUCCESS));
        events.publishEvent(new ArchitectureChangeResolved(projectId, key, accepted, r));
    }

    // Queries -------------------------------------------------------------------------------------------

    public List<ArtifactVersion> artifacts(UUID projectId) {
        return store.currentArtifacts(projectId);
    }

    public List<ArtifactVersion> versions(UUID projectId, ArchitectureArtifactType type) {
        return store.artifactVersions(projectId, type.name());
    }

    public List<DiagramRow> diagrams(UUID projectId) {
        return store.currentDiagrams(projectId);
    }

    public List<AdrRow> adrs(UUID projectId) {
        return store.currentAdrs(projectId);
    }

    public List<ChangeRequestRow> changeRequests(UUID projectId) {
        return store.changeRequests(projectId);
    }

    @Override
    public int artifactCount(UUID projectId) {
        return store.currentArtifacts(projectId).size();
    }

    @Override
    public String packageHash(UUID projectId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (ArtifactVersion a : store.currentArtifacts(projectId)) {
                md.update(("A|" + a.artifactType() + "|" + a.versionNo() + "|" + a.title() + "|" + a.content() + "|"
                        + a.basisJson() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            for (DiagramRow d : store.currentDiagrams(projectId)) {
                md.update(("D|" + d.diagramKey() + "|" + d.versionNo() + "|" + d.format() + "|" + d.source() + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            for (AdrRow r : store.currentAdrs(projectId)) {
                md.update(("R|" + r.adrKey() + "|" + r.versionNo() + "|" + r.status() + "|" + r.decision() + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public List<String> openChangeRequests(UUID projectId) {
        return store.changeRequests(projectId).stream().filter(c -> "OPEN".equals(c.status())).map(ChangeRequestRow::acrKey).toList();
    }
}
