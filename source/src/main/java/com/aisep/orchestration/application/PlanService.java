package com.aisep.orchestration.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.orchestration.domain.PlanValidator;
import com.aisep.orchestration.domain.ProposedTask;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.PlanRow;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.TaskRow;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.ProjectSummary;
import com.aisep.project.api.Stage;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.shared.Errors;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plans proposed by the Orchestrator (FR-ORC-001, -002) and the Developer's implementation plan
 * (FR-AGT-005). A rejected proposal changes nothing and returns every reason.
 */
@Service
public class PlanService {

    /** A refused plan with all reasons, returned to the Orchestrator so it can correct itself. */
    public static final class PlanRejected extends com.aisep.shared.AisepException {
        private static final long serialVersionUID = 1L;
        private final transient List<String> reasons;

        PlanRejected(List<String> reasons) {
            super("PLAN_REJECTED", org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT,
                    "The plan was not accepted: " + String.join(" ", reasons));
            this.reasons = List.copyOf(reasons);
        }

        public List<String> reasons() {
            return reasons;
        }
    }

    public record ImplementationItem(String key, String title, String description, List<String> requirementKeys) {}

    public static final Set<ProjectState> PLANNABLE = Set.of(ProjectState.BASELINED, ProjectState.IN_PROGRESS,
            ProjectState.AWAITING_APPROVAL, ProjectState.PAUSED_BLOCKED, ProjectState.PAUSED_BUDGET,
            ProjectState.DELIVERED_LIMITED_SCOPE);

    private final JdbcOrchestrationStore store;
    private final ProjectDirectory projects;
    private final Capabilities capabilities;
    private final BaselineQuery baselines;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    PlanService(JdbcOrchestrationStore store, ProjectDirectory projects, Capabilities capabilities, BaselineQuery baselines,
            AccessDecisions access, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.projects = projects;
        this.capabilities = capabilities;
        this.baselines = baselines;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Validates and stores a plan; it replaces the active plan, whose pending work tasks are
     * superseded (finished tasks stay). Stored task keys are assigned here (T-n) so they are never reused.
     */
    @Transactional
    public PlanRow propose(UUID actorId, UUID projectId, @Nullable UUID sessionId, String goal, String summary,
            List<ProposedTask> tasks) {
        access.require(AccessRequest.of(actorId, Operation.PLAN_CREATE, projectId));
        ProjectSummary p = projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        if (!PLANNABLE.contains(p.state())) {
            throw new Errors.RuleViolation("NOT_PLANNABLE", "Plans are made after the requirements baseline is approved (BR-22).");
        }
        BaselineQuery.ApprovedBaseline baseline = baselines.approved(projectId)
                .orElseThrow(() -> new Errors.RuleViolation("NO_BASELINE", "There is no approved requirements baseline (BR-22)."));
        store.lockProject(projectId);
        Set<Capability> held = capabilities.capabilitiesOf(List.of(actorId)).getOrDefault(actorId, Set.of());
        Set<String> keys = baseline.requirements().stream().map(BaselineQuery.BaselineRequirement::key).collect(Collectors.toSet());
        Set<Stage> complete = store.stages(projectId).stream().filter(s -> "COMPLETE".equals(s.status()))
                .map(s -> Stage.valueOf(s.stage())).collect(Collectors.toSet());
        PlanValidator.Result result = PlanValidator.validate(tasks, p.targetScope(), held, keys, complete);
        if (!result.valid()) {
            audit.recordIndependently(AuditEvent.byUser(actorId, "PLAN_REJECTED", projectId,
                    Map.of("reasons", String.join(" | ", result.errors())), AuditEvent.Outcome.FAILURE));
            throw new PlanRejected(result.errors());
        }
        Instant now = clock.instant();
        store.supersedePlans(projectId);
        PlanRow plan = new PlanRow(UUID.randomUUID(), projectId, store.nextPlanVersion(projectId), "ACTIVE",
                goal == null || goal.isBlank() ? "Deliver the target scope" : goal.strip(),
                summary == null ? "" : summary.strip(), actorId, sessionId, now);
        store.insertPlan(plan);
        Map<String, UUID> ids = new HashMap<>();
        Map<String, String> assigned = new LinkedHashMap<>();
        for (PlanValidator.ValidTask v : result.tasks()) {
            String key = "T-" + store.nextTaskNo(projectId);
            UUID id = UUID.randomUUID();
            store.insertTask(new TaskRow(id, projectId, plan.id(), key, "WORK", v.proposed().title().strip(),
                    v.proposed().description().strip(), v.stage().name(), v.stage().capability().name(), "PENDING",
                    json.writeValueAsString(v.proposed().requirementKeys() == null ? List.of() : v.proposed().requirementKeys()),
                    null, null, 0, null, 0, now, null, null));
            ids.put(v.proposed().key(), id);
            assigned.put(v.proposed().key(), key);
        }
        for (PlanValidator.ValidTask v : result.tasks()) {
            for (String d : v.proposed().dependsOn() == null ? List.<String>of() : v.proposed().dependsOn()) {
                store.insertDependency(ids.get(v.proposed().key()), ids.get(d));
            }
        }
        audit.record(AuditEvent.byUser(actorId, "PLAN_ACCEPTED", projectId, Map.of("planVersion", plan.planVersion(),
                "tasks", result.tasks().size(), "keys", assigned.toString()), AuditEvent.Outcome.SUCCESS));
        return plan;
    }

    /** Stores a new version of the implementation plan; every item links to baseline requirements (FR-AGT-005). */
    @Transactional
    public int submitImplementationPlan(UUID actorId, UUID projectId, @Nullable UUID sessionId, String summary,
            List<ImplementationItem> items) {
        access.require(AccessRequest.of(actorId, Operation.DEV_PLAN_SUBMIT, projectId));
        BaselineQuery.ApprovedBaseline baseline = baselines.approved(projectId)
                .orElseThrow(() -> new Errors.RuleViolation("NO_BASELINE", "There is no approved requirements baseline."));
        Set<String> keys = baseline.requirements().stream().map(BaselineQuery.BaselineRequirement::key).collect(Collectors.toSet());
        if (items == null || items.isEmpty() || items.size() > 200) {
            throw new Errors.BadRequest("ITEMS_REQUIRED", "An implementation plan has 1 to 200 items.");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ImplementationItem i : items) {
            if (i.key() == null || i.key().isBlank() || !seen.add(i.key())) {
                throw new Errors.BadRequest("INVALID_ITEM", "Every item needs its own key.");
            }
            if (i.title() == null || i.title().isBlank()) {
                throw new Errors.BadRequest("INVALID_ITEM", i.key() + ": give a title.");
            }
            if (i.requirementKeys() == null || i.requirementKeys().isEmpty()) {
                throw new Errors.BadRequest("REQUIREMENT_REFERENCE_REQUIRED", i.key() + " must link to at least one requirement ID.");
            }
            for (String r : i.requirementKeys()) {
                if (!keys.contains(r)) {
                    throw new Errors.BadRequest("UNKNOWN_REQUIREMENT", i.key() + ": " + r + " is not in the approved baseline.");
                }
            }
        }
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("baselineNo", baseline.baselineNo());
        inputs.put("baselineHash", baseline.contentHash());
        if (sessionId != null) {
            inputs.put("agentSessionId", sessionId.toString());
        }
        int v = store.insertImplementationPlan(projectId, summary == null ? "" : summary.strip(), json.writeValueAsString(items),
                json.writeValueAsString(inputs), actorId, sessionId, clock.instant());
        audit.record(AuditEvent.byUser(actorId, "IMPLEMENTATION_PLAN_SUBMITTED", projectId, Map.of("version", v,
                "items", items.size()), AuditEvent.Outcome.SUCCESS));
        return v;
    }

    /** SHA-256 of the latest implementation plan, the artifact of the DEVELOPMENT_PLAN checkpoint. */
    public java.util.Optional<String> implementationPlanHash(UUID projectId) {
        return store.latestImplementationPlan(projectId).map(p -> sha256(p.versionNo() + "|" + p.summary() + "|" + p.itemsJson()));
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
