package com.aisep.requirements.application;

import com.aisep.approval.api.ApprovalDecided;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.approval.api.Decision;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.domain.BaselineHash;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.BaselineRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.ChangeRequestRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.Current;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.RegisterRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.RequirementRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Baselines and change requests (FR-REQ-029..031, BR-22, BR-23). A baseline draft freezes the
 * current requirement versions and registers under a SHA-256; the REQUIREMENT_BASELINE checkpoint
 * approves that exact content. After baseline, changes go through change requests that produce
 * the next baseline once approved.
 */
@Service
public class BaselineService {

    public static final String BASELINE_ARTIFACT = "requirement-baseline";
    public static final String CHANGE_ARTIFACT = "change-request";
    private static final Set<String> ACTIVE = Set.of("PROPOSED", "CONFIRMED");

    /** A change in a change request: ADD a requirement, MODIFY or WITHDRAW an existing one. */
    public record Change(@Size(max = 64) String action, @Nullable @Size(max = 300) String reqKey, @Nullable @Size(max = 64) String type, @Nullable @Size(max = 100_000) String text,
            @Nullable @Size(max = 64) String priority, @Nullable @Size(max = 100_000) String acceptanceCriteria) {}

    private final JdbcRequirementStore store;
    private final RequirementService requirements;
    private final Approvals approvals;
    private final ProjectDirectory projects;
    private final ProjectLifecycle lifecycle;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    BaselineService(JdbcRequirementStore store, RequirementService requirements, Approvals approvals,
            ProjectDirectory projects, ProjectLifecycle lifecycle, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.requirements = requirements;
        this.approvals = approvals;
        this.projects = projects;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    public List<BaselineRow> baselines(UUID projectId) {
        return store.baselines(projectId);
    }

    public BaselineRow baseline(UUID baselineId) {
        return store.baseline(baselineId).orElseThrow(() -> new Errors.NotFound("The baseline"));
    }

    public Optional<BaselineRow> approved(UUID projectId) {
        return store.baselines(projectId).stream().filter(b -> "APPROVED".equals(b.status())).findFirst();
    }

    /** Canonical JSON of the registers, sorted by key, for snapshots and hashing. */
    String registersJson(UUID projectId) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (RegisterRow r : store.registers(projectId, null)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", r.entryKey());
            m.put("register", r.register());
            m.put("text", r.text());
            m.put("source", r.source());
            list.add(m);
        }
        list.sort(java.util.Comparator.comparing(m -> (String) m.get("key")));
        return json.writeValueAsString(list);
    }

    private List<Current> active(UUID projectId) {
        return store.current(projectId).stream().filter(c -> ACTIVE.contains(c.requirement().status())).toList();
    }

    /** The hash the current requirement set and registers would have as a baseline. */
    String currentHash(UUID projectId) {
        List<BaselineHash.Item> items = active(projectId).stream()
                .map(c -> new BaselineHash.Item(c.requirement().reqKey(), c.version().id().toString())).toList();
        return BaselineHash.of(items, registersJson(projectId));
    }

    /**
     * Creates a baseline draft and asks for its approval (FR-REQ-029, -030). Refused while a
     * mandatory question is open or another draft waits for approval.
     */
    @Transactional
    public BaselineRow createDraft(UUID actor, UUID projectId, String summary) {
        ProjectState state = projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project")).state();
        if (state != ProjectState.ANALYSIS && state != ProjectState.CLARIFICATION) {
            throw new Errors.RuleViolation("STATE_FORBIDS", "A baseline draft is created during analysis or clarification.");
        }
        long open = store.openMandatory(projectId);
        if (open > 0) {
            throw new Errors.RuleViolation("MANDATORY_QUESTIONS_OPEN", open + " mandatory question(s) are still open.");
        }
        if (store.baselines(projectId).stream().anyMatch(b -> "PENDING_APPROVAL".equals(b.status()))) {
            throw new Errors.Conflict("BASELINE_PENDING", "A baseline draft is already waiting for approval.");
        }
        List<Current> items = active(projectId);
        if (items.isEmpty()) {
            throw new Errors.RuleViolation("NO_REQUIREMENTS", "There are no requirements to baseline.");
        }
        String registers = registersJson(projectId);
        String hash = BaselineHash.of(items.stream().map(c -> new BaselineHash.Item(c.requirement().reqKey(),
                c.version().id().toString())).toList(), registers);
        Instant now = clock.instant();
        UUID id = Ids.newId();
        int no = store.nextBaselineNo(projectId);
        store.insertBaseline(new BaselineRow(id, projectId, no, "PENDING_APPROVAL", hash, registers, summary.trim(), null,
                null, actor, now, null));
        for (Current c : items) {
            store.insertBaselineItem(id, c.version().id(), c.requirement().reqKey());
        }
        lifecycle.transition(projectId, state, ProjectState.BASELINE_PENDING, actor, "Baseline " + no + " drafted");
        audit.record(AuditEvent.byUser(actor, "BASELINE_DRAFTED", projectId,
                Map.of("baselineNo", no, "items", items.size(), "contentHash", hash), AuditEvent.Outcome.SUCCESS));
        if (approvals.required(projectId, Checkpoint.REQUIREMENT_BASELINE)) {
            ApprovalView approval = approvals.request(projectId, Checkpoint.REQUIREMENT_BASELINE, BASELINE_ARTIFACT,
                    id.toString(), hash, "Requirement baseline " + no + " (" + items.size() + " requirements)", actor);
            store.setBaselineStatus(id, "PENDING_APPROVAL", approval.id(), null);
        } else {
            approveBaseline(id, null, actor);
        }
        return baseline(id);
    }

    private void approveBaseline(UUID baselineId, @Nullable UUID approvalId, @Nullable UUID actor) {
        BaselineRow b = store.lockBaseline(baselineId).orElseThrow();
        if (!"PENDING_APPROVAL".equals(b.status())) {
            return;
        }
        Instant now = clock.instant();
        store.setBaselineStatus(baselineId, "APPROVED", approvalId, now);
        store.supersedeApproved(b.projectId(), baselineId);
        if (projects.find(b.projectId()).orElseThrow().state() == ProjectState.BASELINE_PENDING) {
            lifecycle.transition(b.projectId(), ProjectState.BASELINE_PENDING, ProjectState.BASELINED, actor,
                    "Baseline " + b.baselineNo() + " approved");
        }
        audit.record(new AuditEvent(actor, actor == null ? AuditEvent.ActorType.SYSTEM : AuditEvent.ActorType.USER,
                "BASELINE_APPROVED", b.projectId(), Map.of("baselineNo", b.baselineNo(), "contentHash", b.contentHash()),
                AuditEvent.Outcome.SUCCESS));
    }

    /** Applies checkpoint decisions on baselines and change requests (after the approval commits). */
    @ApplicationModuleListener
    void on(ApprovalDecided event) {
        if (BASELINE_ARTIFACT.equals(event.artifactType())) {
            UUID baselineId = UUID.fromString(event.artifactId());
            if (event.decision() == Decision.APPROVED) {
                approveBaseline(baselineId, event.approvalId(), null);
            } else {
                BaselineRow b = store.lockBaseline(baselineId).orElseThrow();
                if ("PENDING_APPROVAL".equals(b.status())) {
                    store.setBaselineStatus(baselineId, "REJECTED", event.approvalId(), clock.instant());
                    if (projects.find(b.projectId()).orElseThrow().state() == ProjectState.BASELINE_PENDING) {
                        lifecycle.transition(b.projectId(), ProjectState.BASELINE_PENDING, ProjectState.CLARIFICATION, null,
                                "Baseline " + b.baselineNo() + " " + event.decision().name().toLowerCase(java.util.Locale.ROOT));
                    }
                }
            }
        } else if (CHANGE_ARTIFACT.equals(event.artifactType())) {
            UUID crId = UUID.fromString(event.artifactId());
            if (event.decision() == Decision.APPROVED) {
                applyChangeRequest(crId, event.approvalId(), null);
            } else {
                store.lockChangeRequest(crId).filter(c -> "PENDING_APPROVAL".equals(c.status()))
                        .ifPresent(c -> store.setChangeRequest(crId, "REJECTED", event.approvalId(), null, clock.instant()));
            }
        }
    }

    // Change requests -------------------------------------------------------------------------------

    public List<ChangeRequestRow> changeRequests(UUID projectId) {
        return store.changeRequests(projectId);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public ChangeRequestRow createChangeRequest(UUID actor, UUID projectId, String title, String description,
            List<Change> changes) {
        BaselineRow current = approved(projectId).orElseThrow(() -> new Errors.RuleViolation("NO_BASELINE",
                "Change requests apply to an approved baseline."));
        if (changes.isEmpty()) {
            throw new Errors.BadRequest("NO_CHANGES", "A change request lists at least one change.");
        }
        if (title.isBlank()) {
            throw new Errors.BadRequest("TITLE_REQUIRED", "Give the change request a title.");
        }
        Set<String> keys = new java.util.HashSet<>(store.baselineKeys(current.id()));
        for (Change c : changes) {
            switch (c.action()) {
                case "ADD" -> {
                    RequirementService.type(c.type() == null ? "" : c.type());
                    RequirementService.checkPriority(c.priority() == null ? "" : c.priority());
                    if (c.text() == null || c.text().isBlank()) {
                        throw new Errors.BadRequest("TEXT_INVALID", "A new requirement needs text.");
                    }
                }
                case "MODIFY", "WITHDRAW" -> {
                    if (c.reqKey() == null || !keys.contains(c.reqKey())) {
                        throw new Errors.BadRequest("REQUIREMENT_UNKNOWN", "Changes apply to requirements of baseline "
                                + current.baselineNo() + ".");
                    }
                    if ("MODIFY".equals(c.action()) && c.priority() != null) {
                        RequirementService.checkPriority(c.priority());
                    }
                }
                default -> throw new Errors.BadRequest("ACTION_INVALID", "Action is ADD, MODIFY or WITHDRAW.");
            }
        }
        String changesJson = json.writeValueAsString(changes);
        String hash = sha256(title + "\n" + description + "\n" + changesJson);
        String key = "CR-" + String.format("%03d", store.nextKey(projectId, "CR"));
        UUID id = Ids.newId();
        store.insertChangeRequest(new ChangeRequestRow(id, projectId, key, title.trim(), description.trim(), changesJson,
                "PENDING_APPROVAL", hash, null, current.baselineNo(), null, actor, clock.instant(), null));
        audit.record(AuditEvent.byUser(actor, "CHANGE_REQUEST_CREATED", projectId,
                Map.of("crKey", key, "changes", changes.size()), AuditEvent.Outcome.SUCCESS));
        if (approvals.required(projectId, Checkpoint.REQUIREMENT_BASELINE)) {
            ApprovalView approval = approvals.request(projectId, Checkpoint.REQUIREMENT_BASELINE, CHANGE_ARTIFACT,
                    id.toString(), hash, key + ": " + title.trim(), actor);
            store.setChangeRequest(id, "PENDING_APPROVAL", approval.id(), null, null);
        } else {
            applyChangeRequest(id, null, actor);
        }
        return store.changeRequest(id).orElseThrow();
    }

    /** Applies an approved change request and creates the next baseline from it (FR-REQ-031). */
    private void applyChangeRequest(UUID crId, @Nullable UUID approvalId, @Nullable UUID actor) {
        ChangeRequestRow cr = store.lockChangeRequest(crId).orElseThrow();
        if (!"PENDING_APPROVAL".equals(cr.status())) {
            return;
        }
        UUID by = actor != null ? actor : cr.createdBy();
        for (JsonNode n : json.readTree(cr.changesJson())) {
            String action = n.path("action").asString();
            String note = cr.crKey() + ": " + cr.title();
            switch (action) {
                case "ADD" -> requirements.create(by, cr.projectId(), new RequirementService.NewRequirement(
                        n.path("type").asString(), n.path("text").asString(), n.path("priority").asString(),
                        n.path("acceptanceCriteria").isString() ? n.path("acceptanceCriteria").asString() : "",
                        List.of(Map.of("changeRequest", cr.crKey())), note), null, "CONFIRMED", false);
                case "MODIFY", "WITHDRAW" -> {
                    Current c = store.current(cr.projectId(), n.path("reqKey").asString()).orElseThrow();
                    RequirementRow r = store.lock(c.requirement().id()).orElseThrow();
                    requirements.newVersion(by, r, new RequirementService.Edit(
                            "MODIFY".equals(action) && n.path("type").isString() ? n.path("type").asString() : null,
                            "MODIFY".equals(action) && n.path("text").isString() ? n.path("text").asString() : null,
                            "MODIFY".equals(action) && n.path("priority").isString() ? n.path("priority").asString() : null,
                            "MODIFY".equals(action) && n.path("acceptanceCriteria").isString()
                                    ? n.path("acceptanceCriteria").asString() : null,
                            "WITHDRAW".equals(action) ? "WITHDRAWN" : "CONFIRMED", note), null);
                }
                default -> throw new IllegalStateException(action);
            }
        }
        List<Current> items = active(cr.projectId());
        String registers = registersJson(cr.projectId());
        String hash = BaselineHash.of(items.stream().map(c -> new BaselineHash.Item(c.requirement().reqKey(),
                c.version().id().toString())).toList(), registers);
        Instant now = clock.instant();
        UUID id = Ids.newId();
        int no = store.nextBaselineNo(cr.projectId());
        store.insertBaseline(new BaselineRow(id, cr.projectId(), no, "APPROVED", hash, registers,
                "From " + cr.crKey() + ": " + cr.title(), approvalId, crId, by, now, now));
        for (Current c : items) {
            store.insertBaselineItem(id, c.version().id(), c.requirement().reqKey());
        }
        store.supersedeApproved(cr.projectId(), id);
        store.setChangeRequest(crId, "APPROVED", approvalId, no, now);
        Map<String, Object> target = new HashMap<>();
        target.put("crKey", cr.crKey());
        target.put("baselineNo", no);
        target.put("contentHash", hash);
        audit.record(new AuditEvent(actor, actor == null ? AuditEvent.ActorType.SYSTEM : AuditEvent.ActorType.USER,
                "CHANGE_REQUEST_APPLIED", cr.projectId(), target, AuditEvent.Outcome.SUCCESS));
    }

    Optional<String> changeRequestHash(UUID projectId, UUID crId) {
        return store.changeRequest(crId).filter(c -> c.projectId().equals(projectId)).map(ChangeRequestRow::contentHash);
    }
}
