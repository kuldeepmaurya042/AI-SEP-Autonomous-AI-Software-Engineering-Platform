package com.aisep.approval.application;

import com.aisep.approval.api.ApprovalDecided;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.approval.api.Decision;
import com.aisep.approval.infrastructure.JdbcApprovalStore;
import com.aisep.approval.spi.ArtifactHashSource;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.project.api.AutonomyMode;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checkpoints and decisions (FR-APR-001..008, BR-11, BR-12). A decision is recorded against the
 * artifact hash of the request and refused if the artifact changed since; only the Owner decides,
 * an administrator may override with a mandatory justification. Approval needs no stage capability.
 */
@Service
public class ApprovalService implements Approvals {

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    /** One checkpoint's status for a project. */
    public record CheckpointStatus(Checkpoint checkpoint, boolean required, boolean mandatoryAllModes,
            @Nullable ApprovalView latest) {}

    /** The artifact changed after approval was requested; the request is kept as SUPERSEDED. */
    public static final class ArtifactChanged extends com.aisep.shared.AisepException {
        private static final long serialVersionUID = 1L;

        ArtifactChanged() {
            super("ARTIFACT_CHANGED", org.springframework.http.HttpStatus.CONFLICT,
                    "The artifact changed after approval was requested; a new request is needed.");
        }
    }

    private final JdbcApprovalStore store;
    private final ProjectDirectory projects;
    private final Map<String, ArtifactHashSource> sources;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    ApprovalService(JdbcApprovalStore store, ProjectDirectory projects, List<ArtifactHashSource> sources,
            AuditRecorder audit, ApplicationEventPublisher events, Clock clock) {
        this.store = store;
        this.projects = projects;
        this.sources = sources.stream().collect(Collectors.toMap(ArtifactHashSource::artifactType, Function.identity()));
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean required(UUID projectId, Checkpoint checkpoint) {
        ProjectSummary p = project(projectId);
        return required(p, checkpoint, store.policies());
    }

    private static boolean required(ProjectSummary p, Checkpoint checkpoint, Map<Checkpoint, Boolean> policies) {
        return checkpoint == Checkpoint.REQUIREMENT_BASELINE || !checkpoint.workflow()
                || p.autonomyMode() == AutonomyMode.APPROVAL_BASED
                || policies.getOrDefault(checkpoint, false);
    }

    @Override
    @Transactional
    public ApprovalView request(UUID projectId, Checkpoint checkpoint, String artifactType, String artifactId,
            String artifactHash, String summary, @Nullable UUID requestedBy) {
        project(projectId);
        if (!HASH.matcher(artifactHash).matches()) {
            throw new IllegalArgumentException("artifactHash must be a lowercase hex SHA-256");
        }
        String current = currentHash(projectId, artifactType, artifactId)
                .orElseThrow(() -> new Errors.NotFound("The artifact"));
        if (!current.equals(artifactHash)) {
            throw new Errors.Conflict("ARTIFACT_CHANGED", "The artifact changed; request approval for its current version.");
        }
        if (checkpoint.workflow()) {
            store.supersedePending(projectId, checkpoint);
        } else {
            store.supersedePending(projectId, checkpoint, artifactType, artifactId);
        }
        UUID id = Ids.newId();
        store.insert(id, projectId, checkpoint, artifactType, artifactId, artifactHash,
                summary.length() > 2000 ? summary.substring(0, 2000) : summary, requestedBy, clock.instant());
        Map<String, Object> target = new HashMap<>();
        target.put("approvalId", id.toString());
        target.put("checkpoint", checkpoint.name());
        target.put("artifactType", artifactType);
        target.put("artifactId", artifactId);
        target.put("artifactHash", artifactHash);
        audit.record(new AuditEvent(requestedBy, requestedBy == null ? AuditEvent.ActorType.SYSTEM : AuditEvent.ActorType.USER,
                "APPROVAL_REQUESTED", projectId, target, AuditEvent.Outcome.SUCCESS));
        return store.find(id).orElseThrow();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isApproved(UUID projectId, Checkpoint checkpoint, String artifactType, String artifactId, String currentHash) {
        return store.latest(projectId, checkpoint, artifactType, artifactId)
                .filter(a -> "APPROVED".equals(a.decision()) && a.artifactHash().equals(currentHash))
                .isPresent();
    }

    /**
     * Records a decision (FR-APR-005, -006). {@code actorIsAdmin} tells whether a non-Owner actor is
     * an administrator; the access check has already limited the caller to the Owner or an administrator.
     */
    @Transactional(noRollbackFor = ArtifactChanged.class)
    public ApprovalView decide(UUID actorId, boolean actorIsAdmin, UUID approvalId, Decision decision, @Nullable String comment) {
        ApprovalView a = store.lock(approvalId).orElseThrow(() -> new Errors.NotFound("The approval"));
        if (!"PENDING".equals(a.decision())) {
            throw new Errors.Conflict("ALREADY_DECIDED", "This approval request is no longer open.");
        }
        ProjectSummary p = project(a.projectId());
        boolean owner = p.ownerId().equals(actorId);
        if (!owner && !actorIsAdmin) {
            throw new Errors.Conflict("NOT_OWNER", "Only the project Owner decides checkpoints.");
        }
        String text = comment == null ? null : comment.trim();
        if ((decision != Decision.APPROVED || !owner) && (text == null || text.isEmpty())) {
            throw new Errors.BadRequest("COMMENT_REQUIRED", owner
                    ? "Explain why you reject or request changes."
                    : "An administrator override needs a justification.");
        }
        if (text != null && text.length() > 4000) {
            throw new Errors.BadRequest("COMMENT_TOO_LONG", "Keep the comment under 4000 characters.");
        }
        Optional<String> current = currentHash(a.projectId(), a.artifactType(), a.artifactId());
        if (current.isEmpty() || !current.get().equals(a.artifactHash())) {
            store.supersede(a.id());
            audit.record(AuditEvent.byUser(actorId, "APPROVAL_SUPERSEDED", a.projectId(),
                    Map.of("approvalId", a.id().toString(), "reason", "ARTIFACT_CHANGED"), AuditEvent.Outcome.SUCCESS));
            throw new ArtifactChanged();
        }
        String type = owner ? "OWNER" : "ADMIN_OVERRIDE";
        store.decide(a.id(), decision.name(), actorId, owner ? "OWNER" : "ADMIN", type, text, clock.instant());
        Map<String, Object> target = new HashMap<>();
        target.put("approvalId", a.id().toString());
        target.put("checkpoint", a.checkpoint().name());
        target.put("decision", decision.name());
        target.put("decisionType", type);
        target.put("artifactType", a.artifactType());
        target.put("artifactId", a.artifactId());
        target.put("artifactHash", a.artifactHash());
        audit.record(AuditEvent.byUser(actorId, "APPROVAL_DECIDED", a.projectId(), target, AuditEvent.Outcome.SUCCESS));
        events.publishEvent(new ApprovalDecided(a.id(), a.projectId(), a.checkpoint(), decision, a.artifactType(),
                a.artifactId(), a.artifactHash(), text));
        return store.find(a.id()).orElseThrow();
    }

    /** Every checkpoint with whether it applies to the project and its latest request (FR-APR-003). */
    @Transactional(readOnly = true)
    public List<CheckpointStatus> checkpoints(UUID projectId) {
        ProjectSummary p = project(projectId);
        Map<Checkpoint, Boolean> policies = store.policies();
        Map<Checkpoint, ApprovalView> latest = new EnumMap<>(Checkpoint.class);
        for (ApprovalView a : store.history(projectId)) {
            if (!"SUPERSEDED".equals(a.decision())) {
                latest.putIfAbsent(a.checkpoint(), a);
            }
        }
        return java.util.Arrays.stream(Checkpoint.values()).filter(Checkpoint::workflow)
                .map(c -> new CheckpointStatus(c, required(p, c, policies), policies.getOrDefault(c, false), latest.get(c)))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ApprovalView> history(UUID projectId) {
        return store.history(projectId);
    }

    // Admin policy (FR-APR-004) ---------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Map<Checkpoint, Boolean> policies() {
        return store.policies();
    }

    @Transactional
    public Map<Checkpoint, Boolean> setPolicy(UUID actorId, Checkpoint checkpoint, boolean mandatory) {
        if (!checkpoint.workflow()) {
            throw new Errors.BadRequest("NOT_A_WORKFLOW_CHECKPOINT", "Deliverable approvals have no policy switch.");
        }
        if (checkpoint == Checkpoint.REQUIREMENT_BASELINE && !mandatory) {
            throw new Errors.RuleViolation("BASELINE_ALWAYS_REQUIRED", "The requirement baseline approval is always required.");
        }
        boolean old = store.policies().getOrDefault(checkpoint, false);
        if (old != mandatory) {
            store.setPolicy(checkpoint, mandatory, actorId);
            audit.record(AuditEvent.byUser(actorId, "APPROVAL_POLICY_CHANGED", null,
                    Map.of("checkpoint", checkpoint.name(), "old", old, "new", mandatory), AuditEvent.Outcome.SUCCESS));
        }
        return store.policies();
    }

    private Optional<String> currentHash(UUID projectId, String artifactType, String artifactId) {
        ArtifactHashSource source = sources.get(artifactType);
        if (source == null) {
            throw new Errors.RuleViolation("ARTIFACT_TYPE_UNKNOWN", "No module provides artifacts of type " + artifactType + ".");
        }
        return source.currentHash(projectId, artifactId);
    }

    private ProjectSummary project(UUID projectId) {
        return projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
    }
}
