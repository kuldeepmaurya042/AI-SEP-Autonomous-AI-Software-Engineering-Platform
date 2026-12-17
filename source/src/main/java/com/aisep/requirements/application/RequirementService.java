package com.aisep.requirements.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.intake.api.DocumentFragments;
import com.aisep.requirements.domain.RequirementType;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.Current;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.RequirementRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.VersionRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Requirements as individual items with immutable versions and never-reused keys (FR-REQ-001..003, FR-REQ-020). */
@Service
public class RequirementService {

    public static final Set<String> PRIORITIES = Set.of("MUST", "SHOULD", "COULD", "WONT");
    public static final Set<String> STATUSES = Set.of("PROPOSED", "CONFIRMED", "REJECTED", "WITHDRAWN");

    /**
     * Source references: {@code {"documentId", "version", "location"}} for a document or {@code
     * {"questionKey"}} for a clarification answer.
     */
    public record NewRequirement(String type, String text, String priority, String acceptanceCriteria,
            List<Map<String, Object>> sourceRefs, String rationale) {}

    public record Edit(@Nullable String type, @Nullable String text, @Nullable String priority,
            @Nullable String acceptanceCriteria, @Nullable String status, String changeNote) {}

    private final JdbcRequirementStore store;
    private final DocumentFragments documents;
    private final AuditRecorder audit;
    private final DraftGuard drafts;
    private final JsonMapper json;
    private final Clock clock;

    RequirementService(JdbcRequirementStore store, DocumentFragments documents, AuditRecorder audit, DraftGuard drafts,
            JsonMapper json, Clock clock) {
        this.store = store;
        this.documents = documents;
        this.audit = audit;
        this.drafts = drafts;
        this.json = json;
        this.clock = clock;
    }

    public List<Current> list(UUID projectId) {
        return store.current(projectId);
    }

    public Current get(UUID requirementId) {
        return store.currentById(requirementId).orElseThrow(() -> new Errors.NotFound("The requirement"));
    }

    public List<VersionRow> versions(UUID requirementId) {
        get(requirementId);
        return store.versions(requirementId);
    }

    static RequirementType type(String raw) {
        try {
            return RequirementType.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("TYPE_INVALID", "Type is one of FUNCTIONAL, NON_FUNCTIONAL, CONSTRAINT, INTERFACE, DATA.");
        }
    }

    static void checkPriority(String priority) {
        if (!PRIORITIES.contains(priority)) {
            throw new Errors.BadRequest("PRIORITY_INVALID", "Priority is one of MUST, SHOULD, COULD, WONT.");
        }
    }

    /** Checks that each reference points to a document version or a question of this project. */
    void checkSources(UUID projectId, List<Map<String, Object>> refs, boolean required) {
        if (required && refs.isEmpty()) {
            throw new Errors.BadRequest("SOURCE_REQUIRED", "Each extracted requirement needs at least one source reference.");
        }
        Set<String> docVersions = new HashSet<>();
        for (DocumentFragments.Fragment f : documents.currentFragments(projectId)) {
            docVersions.add(f.documentId() + "@" + f.version());
        }
        for (Map<String, Object> ref : refs) {
            if (ref.get("changeRequest") instanceof String) {
                continue;
            }
            if (ref.get("questionKey") instanceof String q) {
                if (store.questionByKey(projectId, q).isEmpty()) {
                    throw new Errors.BadRequest("SOURCE_INVALID", "Unknown question " + q + ".");
                }
            } else if (ref.get("documentId") instanceof String d && ref.get("version") instanceof Number v) {
                if (!docVersions.contains(d + "@" + v.intValue())) {
                    throw new Errors.BadRequest("SOURCE_INVALID", "Unknown document version " + d + " v" + v + ".");
                }
            } else {
                throw new Errors.BadRequest("SOURCE_INVALID",
                        "A source is {documentId, version, location} or {questionKey}.");
            }
        }
    }

    @Transactional
    public Current create(UUID actor, UUID projectId, NewRequirement body, @Nullable UUID agentSessionId, String status,
            boolean sourceRequired) {
        RequirementType t = type(body.type());
        checkPriority(body.priority());
        if (body.text().isBlank() || body.text().length() > 10_000) {
            throw new Errors.BadRequest("TEXT_INVALID", "A requirement has 1 to 10 000 characters.");
        }
        checkSources(projectId, body.sourceRefs(), sourceRequired);
        drafts.contentChanged(projectId, actor);
        Instant now = clock.instant();
        String key = t.key(store.nextKey(projectId, t.prefix()));
        UUID id = Ids.newId();
        store.insertRequirement(new RequirementRow(id, projectId, key, t.name(), status, 1, now, now));
        store.insertVersion(new VersionRow(Ids.newId(), id, 1, t.name(), status, body.text().trim(), body.priority(),
                body.acceptanceCriteria().trim(), json.writeValueAsString(body.sourceRefs()), body.rationale().trim(),
                agentSessionId == null ? "Created" : "Extracted by the Requirements Analyst", actor, agentSessionId, now));
        Map<String, Object> target = new HashMap<>();
        target.put("requirementKey", key);
        target.put("agentSessionId", agentSessionId == null ? "" : agentSessionId.toString());
        audit.record(AuditEvent.byUser(actor, "REQUIREMENT_CREATED", projectId, target, AuditEvent.Outcome.SUCCESS));
        return store.currentById(id).orElseThrow();
    }

    /** Applies an edit as a new version; {@code expectedVersion} guards against lost updates. */
    @Transactional
    public Current edit(UUID actor, UUID requirementId, Edit edit, int expectedVersion) {
        RequirementRow r = store.lock(requirementId).orElseThrow(() -> new Errors.NotFound("The requirement"));
        if (r.currentVersion() != expectedVersion) {
            throw new Errors.Conflict("VERSION_CONFLICT", "The requirement changed since you opened it (now version "
                    + r.currentVersion() + ").");
        }
        Current result = newVersion(actor, r, edit, null);
        if (result.requirement().currentVersion() != expectedVersion) {
            drafts.contentChanged(r.projectId(), actor);
        }
        return result;
    }

    Current newVersion(UUID actor, RequirementRow r, Edit edit, @Nullable UUID agentSessionId) {
        Current cur = store.currentById(r.id()).orElseThrow();
        VersionRow v = cur.version();
        String type = edit.type() == null ? v.type() : type(edit.type()).name();
        String text = edit.text() == null ? v.text() : edit.text().trim();
        String priority = edit.priority() == null ? v.priority() : edit.priority();
        String ac = edit.acceptanceCriteria() == null ? v.acceptanceCriteria() : edit.acceptanceCriteria().trim();
        String status = edit.status() == null ? r.status() : edit.status();
        checkPriority(priority);
        if (!STATUSES.contains(status)) {
            throw new Errors.BadRequest("STATUS_INVALID", "Status is one of PROPOSED, CONFIRMED, REJECTED, WITHDRAWN.");
        }
        if (text.isBlank() || text.length() > 10_000) {
            throw new Errors.BadRequest("TEXT_INVALID", "A requirement has 1 to 10 000 characters.");
        }
        // A changed type keeps the original key: keys are never reissued (FR-REQ-003).
        if (type.equals(v.type()) && text.equals(v.text()) && priority.equals(v.priority()) && ac.equals(v.acceptanceCriteria())
                && status.equals(r.status())) {
            return cur;
        }
        Instant now = clock.instant();
        int no = r.currentVersion() + 1;
        store.insertVersion(new VersionRow(Ids.newId(), r.id(), no, type, status, text, priority, ac, v.sourceRefsJson(),
                v.rationale(), edit.changeNote().isBlank() ? "Edited" : edit.changeNote().trim(), actor, agentSessionId, now));
        store.setCurrent(r.id(), no, type, status, now);
        audit.record(AuditEvent.byUser(actor, "REQUIREMENT_VERSIONED", r.projectId(),
                Map.of("requirementKey", r.reqKey(), "version", no, "status", status), AuditEvent.Outcome.SUCCESS));
        return store.currentById(r.id()).orElseThrow();
    }

    List<Map<String, Object>> refs(JsonNode node) {
        List<Map<String, Object>> refs = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode n : node) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = json.convertValue(n, Map.class);
                refs.add(m);
            }
        }
        return refs;
    }
}
