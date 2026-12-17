package com.aisep.orchestration.application;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.Operation;
import com.aisep.agent.api.AgentSessions;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.orchestration.api.FixLoop;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.StageRow;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.StateRow;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.TaskRow;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.ProjectSummary;
import com.aisep.project.api.Stage;
import com.aisep.requirements.api.ArchitectureQuery;
import com.aisep.scm.api.SourceStatus;
import com.aisep.shared.AisepException;
import com.aisep.shared.Errors;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The deterministic workflow engine (SDD 7.2, 7.3; ADR-07). Each {@link #advance} step reads the
 * current state, re-checks the user who started execution, synchronises finished sessions, and
 * then starts what may run: stages in order, the implementation plan and its checkpoint before
 * development work, completion checkpoints by mode, and pauses for blocked mandatory stages,
 * budgets and the fix-loop limit. A model never decides any of this.
 */
@Service
public class ExecutionEngine implements FixLoop {

    public static final String ADVANCE_JOB = "orchestration.advance";
    public static final String STAGE_RESULT = "stage-result";
    public static final String IMPLEMENTATION_PLAN = "implementation-plan";
    private static final int MAX_TASK_ATTEMPTS = 2;
    private static final Logger log = LoggerFactory.getLogger(ExecutionEngine.class);

    private final JdbcOrchestrationStore store;
    private final ProjectDirectory projects;
    private final ProjectLifecycle lifecycle;
    private final Capabilities capabilities;
    private final AccessDecisions access;
    private final AgentSessions sessions;
    private final JobScheduler jobs;
    private final Approvals approvals;
    private final ArchitectureQuery architecture;
    private final SourceStatus source;
    private final PreflightService preflight;
    private final PlanService plans;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;
    private final com.aisep.defects.api.DefectQuery defects;
    private final com.aisep.securitytesting.api.FindingQuery findings;

    ExecutionEngine(JdbcOrchestrationStore store, ProjectDirectory projects, ProjectLifecycle lifecycle, Capabilities capabilities,
            AccessDecisions access, AgentSessions sessions, JobScheduler jobs, Approvals approvals, ArchitectureQuery architecture,
            SourceStatus source, PreflightService preflight, PlanService plans, AuditRecorder audit, JsonMapper json, Clock clock,
            com.aisep.defects.api.DefectQuery defects, com.aisep.securitytesting.api.FindingQuery findings) {
        this.defects = defects;
        this.findings = findings;
        this.store = store;
        this.projects = projects;
        this.lifecycle = lifecycle;
        this.capabilities = capabilities;
        this.access = access;
        this.sessions = sessions;
        this.jobs = jobs;
        this.approvals = approvals;
        this.architecture = architecture;
        this.source = source;
        this.preflight = preflight;
        this.plans = plans;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    private ProjectSummary project(UUID projectId) {
        return projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
    }

    private void transition(ProjectSummary p, ProjectState target, String reason) {
        if (p.state() != target) {
            lifecycle.transition(p.id(), p.state(), target, null, reason);
        }
    }

    // Start, pause, resume (FR-ORC-003, -004) -------------------------------------------------------

    /**
     * Confirms the pre-flight result and starts (or restarts) execution with the confirming user as
     * the requester of every task (BR-04). Stages outside the target scope are recorded NOT_PERFORMED.
     */
    @Transactional
    public PreflightService.Report confirmAndStart(UUID actorId, UUID projectId) {
        access.require(AccessRequest.of(actorId, Operation.EXECUTION_CONTROL, projectId));
        store.lockProject(projectId);
        ProjectSummary p = project(projectId);
        if (!PlanService.PLANNABLE.contains(p.state()) || p.state() == ProjectState.AWAITING_APPROVAL) {
            throw new Errors.RuleViolation("NOT_STARTABLE", "Execution starts after the baseline is approved and not while a checkpoint waits.");
        }
        if (store.activePlan(projectId).isEmpty()) {
            throw new Errors.RuleViolation("NO_PLAN", "There is no plan yet; ask the Orchestrator for one.");
        }
        PreflightService.Report report = preflight.check(projectId, actorId);
        if (!report.canStart()) {
            throw new Errors.RuleViolation("PREFLIGHT_BLOCKED", report.blocker() == null ? "Nothing can run." : report.blocker());
        }
        Instant now = clock.instant();
        store.insertPreflight(UUID.randomUUID(), projectId, store.activePlan(projectId).get().id(),
                json.writeValueAsString(report.stages()), actorId, now, true);
        Map<String, StageRow> stages = stageMap(projectId);
        for (Stage s : Stage.values()) {
            StageRow existing = stages.get(s.name());
            if (!p.targetScope().contains(s)) {
                store.setStage(projectId, s.name(), "NOT_PERFORMED", "Outside the target scope.", now);
            } else if (existing == null || !"COMPLETE".equals(existing.status())) {
                store.setStage(projectId, s.name(), existing != null && "IN_PROGRESS".equals(existing.status()) ? "IN_PROGRESS" : "PENDING",
                        null, now);
            }
        }
        store.startState(projectId, actorId, now);
        transition(p, ProjectState.IN_PROGRESS, "Execution started");
        audit.record(AuditEvent.byUser(actorId, "EXECUTION_STARTED", projectId, Map.of("stages",
                report.stages().stream().map(r -> r.stage() + ":" + r.status()).collect(Collectors.joining(","))),
                AuditEvent.Outcome.SUCCESS));
        requestAdvance(projectId);
        return report;
    }

    @Transactional
    public void pause(UUID actorId, UUID projectId) {
        access.require(AccessRequest.of(actorId, Operation.EXECUTION_CONTROL, projectId));
        store.lockProject(projectId);
        StateRow s = store.state(projectId).orElseThrow(() -> new Errors.Conflict("NOT_RUNNING", "Execution has not started."));
        if (!"RUNNING".equals(s.status())) {
            throw new Errors.Conflict("NOT_RUNNING", "Execution is not running.");
        }
        pauseBlocked(projectId, "Paused by a user; running sessions finish, no new task starts.");
        audit.record(AuditEvent.byUser(actorId, "EXECUTION_PAUSED", projectId, Map.of(), AuditEvent.Outcome.SUCCESS));
    }

    /** Resumes a paused execution; the resuming user becomes the requester of the tasks started from now on. */
    @Transactional
    public void resume(UUID actorId, UUID projectId) {
        access.require(AccessRequest.of(actorId, Operation.EXECUTION_CONTROL, projectId));
        store.lockProject(projectId);
        StateRow s = store.state(projectId).orElseThrow(() -> new Errors.Conflict("NOT_PAUSED", "Execution has not started."));
        if (!"PAUSED".equals(s.status())) {
            throw new Errors.Conflict("NOT_PAUSED", "Execution is not paused.");
        }
        ProjectSummary p = project(projectId);
        Instant now = clock.instant();
        store.startState(projectId, actorId, now);
        for (StageRow st : store.stages(projectId)) {
            if ("BLOCKED".equals(st.status())) {
                boolean inScope = p.targetScope().contains(Stage.valueOf(st.stage()));
                store.setStage(projectId, st.stage(), inScope ? "PENDING" : "NOT_PERFORMED", inScope ? null : "Outside the target scope.",
                        now);
                if (!inScope) {
                    store.cancelPendingTasks(projectId, st.stage());
                }
            } else if (!p.targetScope().contains(Stage.valueOf(st.stage())) && !"COMPLETE".equals(st.status())) {
                store.setStage(projectId, st.stage(), "NOT_PERFORMED", "Outside the target scope.", now);
                store.cancelPendingTasks(projectId, st.stage());
            }
        }
        // A task whose job paused (NFR-REL-02) continues where it stopped.
        for (TaskRow t : store.tasks(projectId)) {
            if ("RUNNING".equals(t.status()) && t.jobId() != null
                    && jobs.find(t.jobId()).map(j -> j.status() == JobStatus.PAUSED_BLOCKED).orElse(false)) {
                jobs.resume(t.jobId());
            }
        }
        transition(p, ProjectState.IN_PROGRESS, "Execution resumed");
        audit.record(AuditEvent.byUser(actorId, "EXECUTION_RESUMED", projectId, Map.of(), AuditEvent.Outcome.SUCCESS));
        requestAdvance(projectId);
    }

    /** Queues one engine step for the project. */
    public void requestAdvance(UUID projectId) {
        jobs.submit(JobRequest.of(ADVANCE_JOB, ConcurrencyClass.SYSTEM,
                json.writeValueAsString(Map.of("projectId", projectId.toString()))).forProject(projectId).withMaxAttempts(3));
    }

    // The engine step -----------------------------------------------------------------------------

    private Map<String, StageRow> stageMap(UUID projectId) {
        Map<String, StageRow> m = new HashMap<>();
        store.stages(projectId).forEach(s -> m.put(s.stage(), s));
        return m;
    }

    @Transactional
    public void advance(UUID projectId) {
        store.lockProject(projectId);
        StateRow state = store.state(projectId).orElse(null);
        if (state == null || !"RUNNING".equals(state.status())) {
            return;
        }
        ProjectSummary p = project(projectId);
        if (p.state().suspended()) {
            return;
        }
        UUID starter = state.startedBy();
        if (access.decide(AccessRequest.of(starter, Operation.EXECUTION_CONTROL, projectId)) instanceof AccessDecision.Deny deny) {
            pauseBlocked(projectId, "The user who started execution may no longer control it (" + deny.reason()
                    + "); another contributor can resume it.");
            return;
        }
        if (!syncRunningTasks(projectId)) {
            return;
        }
        if (!ensureAssessments(projectId, p)) {
            return;
        }
        for (int guard = 0; guard < 10; guard++) {
            if (!step(projectId, starter)) {
                return;
            }
        }
    }

    /** Updates RUNNING tasks from their jobs. Returns false when the engine paused. */
    private boolean syncRunningTasks(UUID projectId) {
        Instant now = clock.instant();
        for (TaskRow t : store.tasks(projectId)) {
            if (!"RUNNING".equals(t.status()) || t.jobId() == null) {
                continue;
            }
            JobView job = jobs.find(t.jobId()).orElse(null);
            if (job == null) {
                continue;
            }
            if (job.status() == JobStatus.PAUSED_BUDGET) {
                pause(projectId, ProjectState.PAUSED_BUDGET, "The AI budget was reached while " + t.taskKey() + " ran.");
                return false;
            }
            if (job.status() == JobStatus.PAUSED_BLOCKED) {
                // NFR-REL-02: the task's session paused (for example the AI provider stayed unavailable);
                // the run pauses with the cause, and resuming the project resumes the task's job.
                String why = job.statusReason() != null ? job.statusReason() : job.errorMessage();
                pauseBlocked(projectId, t.taskKey() + " paused: " + (why == null ? "its job is blocked." : why));
                return false;
            }
            if (!job.status().isTerminal()) {
                continue;
            }
            AgentSessions.Outcome outcome = t.assignedSessionId() == null ? null
                    : sessions.outcome(t.assignedSessionId()).orElse(null);
            String sessionStatus = outcome == null ? "UNKNOWN" : outcome.status();
            if (job.status() == JobStatus.SUCCEEDED && "COMPLETED".equals(sessionStatus)) {
                store.taskFinished(t.id(), "DONE", "Session completed.", now);
            } else if (job.status() == JobStatus.CANCELLED_PERMISSION || "CANCELLED_PERMISSION".equals(sessionStatus)) {
                store.taskFinished(t.id(), "FAILED", "Stopped: the requester lost a needed right.", now);
                pauseBlocked(projectId, t.taskKey() + " was stopped because the requester lost a right it needs (BR-05).");
                return false;
            } else {
                String detail = outcome == null || outcome.detail() == null ? "" : ": " + outcome.detail();
                store.taskFinished(t.id(), "FAILED", "Session " + sessionStatus.toLowerCase(java.util.Locale.ROOT) + detail, now);
                if (t.attempts() < MAX_TASK_ATTEMPTS) {
                    store.taskRequeued(t.id());
                } else {
                    pauseBlocked(projectId, t.taskKey() + " failed " + t.attempts() + " times (" + sessionStatus + detail
                            + "); fix the cause and resume.");
                    return false;
                }
            }
        }
        return true;
    }

    private @Nullable Stage currentStage(UUID projectId) {
        Map<String, StageRow> stages = stageMap(projectId);
        for (Stage s : Stage.values()) {
            StageRow r = stages.get(s.name());
            if (r != null && !"COMPLETE".equals(r.status()) && !"NOT_PERFORMED".equals(r.status())) {
                return s;
            }
        }
        return null;
    }

    private Set<Capability> held(UUID userId) {
        return capabilities.capabilitiesOf(List.of(userId)).getOrDefault(userId, Set.of());
    }

    /** One pass over the current stage. Returns true when the next stage should be looked at now. */
    private boolean step(UUID projectId, UUID starter) {
        Instant now = clock.instant();
        Stage stage = currentStage(projectId);
        if (stage == null) {
            finish(projectId);
            return false;
        }
        if (!held(starter).contains(stage.capability())) {
            store.setStage(projectId, stage.name(), "BLOCKED", "Needs the " + stage.capability() + " capability.", now);
            pauseBlocked(projectId, "The " + stage + " stage is in the target scope but the requester lacks the "
                    + stage.capability() + " capability (FR-ORC-005). Grant it, or remove the stage from the target scope "
                    + "in Settings, then resume.");
            return false;
        }
        List<TaskRow> all = store.tasks(projectId);
        Map<UUID, TaskRow> byId = all.stream().collect(Collectors.toMap(TaskRow::id, t -> t));
        List<TaskRow> stageTasks = all.stream().filter(t -> t.stage().equals(stage.name()))
                .filter(t -> !Set.of("SUPERSEDED", "CANCELLED").contains(t.status())).toList();
        if (stageTasks.isEmpty()) {
            pauseBlocked(projectId, "The active plan has no task for " + stage + "; ask the Orchestrator for a new plan, then resume.");
            return false;
        }
        store.setStage(projectId, stage.name(), "IN_PROGRESS", null, now);
        boolean workGateOpen = true;
        if (stage == Stage.DEVELOPMENT) {
            workGateOpen = developmentPlanGate(projectId, starter, stageTasks);
            if (!workGateOpen && !"RUNNING".equals(store.state(projectId).map(StateRow::status).orElse(""))) {
                return false;
            }
            stageTasks = store.tasks(projectId).stream().filter(t -> t.stage().equals(stage.name()))
                    .filter(t -> !Set.of("SUPERSEDED", "CANCELLED").contains(t.status())).toList();
        }
        Map<UUID, List<UUID>> deps = new HashMap<>();
        for (UUID[] d : store.dependencies(projectId)) {
            deps.computeIfAbsent(d[0], k -> new ArrayList<>()).add(d[1]);
        }
        boolean running = false;
        for (TaskRow t : stageTasks) {
            if ("RUNNING".equals(t.status())) {
                running = true;
                continue;
            }
            if (!"PENDING".equals(t.status())) {
                continue;
            }
            if (!workGateOpen && !"PLANNING".equals(t.kind())) {
                continue;
            }
            boolean ready = deps.getOrDefault(t.id(), List.of()).stream().map(byId::get)
                    .allMatch(d -> d == null || Set.of("DONE", "SUPERSEDED", "CANCELLED").contains(d.status()));
            if (!ready) {
                continue;
            }
            if (!startTask(projectId, starter, t)) {
                return false;
            }
            running = true;
        }
        if (running) {
            return false;
        }
        if (!workGateOpen) {
            return false;
        }
        boolean allDone = stageTasks.stream().allMatch(t -> "DONE".equals(t.status()));
        if (!allDone) {
            pauseBlocked(projectId, "No task of " + stage + " can start: " + stageTasks.stream()
                    .filter(t -> !"DONE".equals(t.status())).map(t -> t.taskKey() + " " + t.status().toLowerCase(java.util.Locale.ROOT))
                    .collect(Collectors.joining(", ")) + ".");
            return false;
        }
        if (stage == Stage.ARCHITECTURE && architecture.artifactCount(projectId) == 0) {
            pauseBlocked(projectId, "The Architect finished without submitting any design artifact.");
            return false;
        }
        if (!architecture.openChangeRequests(projectId).isEmpty() && stage == Stage.ARCHITECTURE) {
            pauseBlocked(projectId, "Architecture change requests are still open: " + architecture.openChangeRequests(projectId)
                    + "; the Architect must answer them.");
            return false;
        }
        Completion c = completion(projectId, stage);
        if (c != null && approvals.required(projectId, c.checkpoint())
                && !approvals.isApproved(projectId, c.checkpoint(), c.artifactType(), c.artifactId(), c.hash())) {
            requestCheckpoint(projectId, starter, c.checkpoint(), c.artifactType(), c.artifactId(), c.hash(),
                    stage + " is complete: " + stageTasks.size() + " task(s) done.");
            return false;
        }
        store.setStage(projectId, stage.name(), "COMPLETE", null, now);
        audit.record(AuditEvent.bySystem("STAGE_COMPLETED", projectId, Map.of("stage", stage.name()), AuditEvent.Outcome.SUCCESS));
        return true;
    }

    private record Completion(Checkpoint checkpoint, String artifactType, String artifactId, String hash) {}

    private @Nullable Completion completion(UUID projectId, Stage stage) {
        return switch (stage) {
            case ARCHITECTURE -> new Completion(Checkpoint.ARCHITECTURE, ArchitectureQuery.PACKAGE_ARTIFACT, projectId.toString(),
                    architecture.packageHash(projectId));
            case DEVELOPMENT -> new Completion(Checkpoint.DEVELOPMENT_COMPLETION, STAGE_RESULT, projectId + ":DEVELOPMENT",
                    stageHash(projectId, Stage.DEVELOPMENT));
            case TESTING -> new Completion(Checkpoint.TESTING_COMPLETION, STAGE_RESULT, projectId + ":TESTING",
                    stageHash(projectId, Stage.TESTING));
            default -> null;
        };
    }

    /** SHA-256 over a stage's finished tasks and the repository head: the artifact of a completion checkpoint. */
    public String stageHash(UUID projectId, Stage stage) {
        StringBuilder sb = new StringBuilder(stage.name()).append('|').append(source.headSha(projectId).orElse("-"));
        store.tasks(projectId).stream().filter(t -> t.stage().equals(stage.name()) && "DONE".equals(t.status()))
                .forEach(t -> sb.append('|').append(t.taskKey()).append(':').append(t.assignedSessionId()).append(':')
                        .append(t.finishedAt()));
        return PlanService.sha256(sb.toString());
    }

    /**
     * Development starts with the implementation plan (FR-AGT-005): a planning task for the
     * Developer, then the DEVELOPMENT_PLAN checkpoint where the mode requires it. Returns true when
     * work tasks may start.
     */
    private boolean developmentPlanGate(UUID projectId, UUID starter, List<TaskRow> stageTasks) {
        Optional<String> hash = plans.implementationPlanHash(projectId);
        List<TaskRow> planning = stageTasks.stream().filter(t -> "PLANNING".equals(t.kind())).toList();
        boolean planningOpen = planning.stream().anyMatch(t -> !"DONE".equals(t.status()));
        if (planning.isEmpty() && hash.isEmpty()) {
            List<String> work = stageTasks.stream().filter(t -> !"PLANNING".equals(t.kind()))
                    .map(t -> t.taskKey() + " " + t.title() + " " + t.requirementKeysJson()).toList();
            createTask(projectId, null, "PLANNING", Stage.DEVELOPMENT, "Prepare the implementation plan",
                    "Read the approved architecture and the baseline, then submit the implementation plan with "
                            + "submit_implementation_plan: items small enough to review, each linked to requirement IDs. "
                            + "Do not change code in this task. Planned development work:\n- " + String.join("\n- ", work),
                    List.of(), 0);
            return false;
        }
        if (planningOpen) {
            return false;
        }
        if (hash.isEmpty()) {
            pauseBlocked(projectId, "The Developer finished planning without submitting an implementation plan.");
            return false;
        }
        if (approvals.required(projectId, Checkpoint.DEVELOPMENT_PLAN)
                && !approvals.isApproved(projectId, Checkpoint.DEVELOPMENT_PLAN, IMPLEMENTATION_PLAN, projectId.toString(), hash.get())) {
            requestCheckpoint(projectId, starter, Checkpoint.DEVELOPMENT_PLAN, IMPLEMENTATION_PLAN, projectId.toString(), hash.get(),
                    "Implementation plan ready for review.");
            return false;
        }
        return true;
    }

    private String goal(UUID projectId, TaskRow t) {
        String planGoal = store.activePlan(projectId).map(JdbcOrchestrationStore.PlanRow::goal).orElse("");
        StringBuilder sb = new StringBuilder();
        sb.append("Task ").append(t.taskKey()).append(" (").append(t.stage()).append("): ").append(t.title()).append("\n\n")
                .append(t.description()).append('\n');
        if (!"[]".equals(t.requirementKeysJson())) {
            sb.append("\nRequirements: ").append(t.requirementKeysJson()).append('\n');
        }
        if (!planGoal.isBlank()) {
            sb.append("\nOverall goal of the plan: ").append(planGoal).append('\n');
        }
        sb.append("\nFinish by stating what you delivered. The platform records the outcome; checkpoints are handled by the platform.");
        return sb.toString();
    }

    private boolean startTask(UUID projectId, UUID starter, TaskRow t) {
        Stage stage = Stage.valueOf(t.stage());
        try {
            AgentSessions.Started started = sessions.start(starter, projectId, PreflightService.ROLES.get(stage), goal(projectId, t),
                    t.id(), "task:" + t.id() + ":" + (t.attempts() + 1));
            store.taskStarted(t.id(), started.sessionId(), started.jobId(), clock.instant());
            audit.record(AuditEvent.bySystem("TASK_STARTED", projectId, Map.of("task", t.taskKey(), "stage", t.stage(),
                    "sessionId", started.sessionId().toString(), "requestedBy", starter.toString()), AuditEvent.Outcome.SUCCESS));
            return true;
        } catch (AccessDenied e) {
            if (e.reason() == AccessDecision.DenyReason.BUDGET_EXHAUSTED) {
                pause(projectId, ProjectState.PAUSED_BUDGET, t.taskKey() + " cannot start: the AI budget is exhausted.");
            } else {
                store.setStage(projectId, t.stage(), "BLOCKED", "Access denied: " + e.reason(), clock.instant());
                pauseBlocked(projectId, t.taskKey() + " cannot start: the requester may not run the "
                        + PreflightService.ROLES.get(stage) + " agent now (" + e.reason() + ").");
            }
            return false;
        } catch (AisepException e) {
            pauseBlocked(projectId, t.taskKey() + " cannot start: " + e.getMessage());
            return false;
        }
    }

    private TaskRow createTask(UUID projectId, @Nullable UUID planId, String kind, Stage stage, String title, String description,
            List<String> requirementKeys, int cycle) {
        TaskRow t = new TaskRow(UUID.randomUUID(), projectId, planId != null ? planId
                : store.activePlan(projectId).map(JdbcOrchestrationStore.PlanRow::id).orElse(null),
                "T-" + store.nextTaskNo(projectId), kind, title, description, stage.name(), stage.capability().name(), "PENDING",
                json.writeValueAsString(requirementKeys), null, null, 0, null, cycle, clock.instant(), null, null);
        store.insertTask(t);
        audit.record(AuditEvent.bySystem("TASK_CREATED", projectId, Map.of("task", t.taskKey(), "kind", kind, "stage",
                stage.name()), AuditEvent.Outcome.SUCCESS));
        return t;
    }

    private void requestCheckpoint(UUID projectId, UUID starter, Checkpoint checkpoint, String artifactType, String artifactId,
            String hash, String summary) {
        StateRow state = store.state(projectId).orElseThrow();
        ApprovalView view = approvals.request(projectId, checkpoint, artifactType, artifactId, hash, summary, starter);
        store.setPendingApproval(projectId, view.id(), checkpoint.name(), clock.instant());
        ProjectSummary p = project(projectId);
        if (p.state() == ProjectState.IN_PROGRESS) {
            transition(p, ProjectState.AWAITING_APPROVAL, "Checkpoint " + checkpoint);
        }
        log.debug("Checkpoint {} requested for project {} (previous pending {})", checkpoint, projectId, state.pendingApprovalId());
    }

    private void pauseBlocked(UUID projectId, String reason) {
        pause(projectId, ProjectState.PAUSED_BLOCKED, reason);
    }

    private void pause(UUID projectId, ProjectState target, String reason) {
        store.setState(projectId, "PAUSED", reason, clock.instant());
        ProjectSummary p = project(projectId);
        if (p.state() == ProjectState.IN_PROGRESS || p.state() == ProjectState.AWAITING_APPROVAL) {
            transition(p, target == ProjectState.PAUSED_BUDGET && p.state() == ProjectState.AWAITING_APPROVAL
                    ? ProjectState.PAUSED_BLOCKED : target, reason);
        }
        audit.record(AuditEvent.bySystem("EXECUTION_PAUSED", projectId, Map.of("reason", reason, "state", target.name()),
                AuditEvent.Outcome.SUCCESS));
    }

    // Decisions and requests from other modules ---------------------------------------------------

    /** A checkpoint decision for the request the engine is waiting on (SRS 6.1 AWAITING_APPROVAL). */
    @Transactional
    public void onDecision(UUID projectId, UUID approvalId, Checkpoint checkpoint, String decision, @Nullable String comment) {
        store.lockProject(projectId);
        StateRow state = store.state(projectId).orElse(null);
        if (state == null || !approvalId.equals(state.pendingApprovalId())) {
            return;
        }
        Instant now = clock.instant();
        store.setPendingApproval(projectId, null, null, now);
        ProjectSummary p = project(projectId);
        String note = comment == null || comment.isBlank() ? "" : " Owner's comment: " + comment.strip();
        switch (decision) {
            case "APPROVED" -> {
                store.setState(projectId, "RUNNING", null, now);
                transition(p, ProjectState.IN_PROGRESS, "Checkpoint " + checkpoint + " approved");
                requestAdvance(projectId);
            }
            case "CHANGES_REQUESTED" -> {
                store.setState(projectId, "RUNNING", null, now);
                transition(p, ProjectState.IN_PROGRESS, "Changes requested at " + checkpoint);
                switch (checkpoint) {
                    case ARCHITECTURE -> {
                        createTask(projectId, null, "REWORK", Stage.ARCHITECTURE, "Rework the architecture",
                                "The Owner requested changes to the architecture." + note, List.of(), 0);
                        store.setStage(projectId, Stage.ARCHITECTURE.name(), "IN_PROGRESS", null, now);
                    }
                    case DEVELOPMENT_PLAN -> createTask(projectId, null, "PLANNING", Stage.DEVELOPMENT,
                            "Revise the implementation plan", "The Owner requested changes to the implementation plan; submit a "
                                    + "new version with submit_implementation_plan." + note, List.of(), 0);
                    case DEVELOPMENT_COMPLETION -> {
                        if (!fix(projectId, "Rework after the development review", "The Owner requested changes at the "
                                + "development completion checkpoint." + note, "REWORK")) {
                            return;
                        }
                    }
                    case TESTING_COMPLETION -> {
                        if (!fix(projectId, "Fix what the testing review found", "The Owner requested changes at the testing "
                                + "completion checkpoint." + note, "FIX")) {
                            return;
                        }
                        store.setStage(projectId, Stage.TESTING.name(), "PENDING", null, now);
                        createTask(projectId, null, "REWORK", Stage.TESTING, "Retest after the fixes",
                                "Run the affected tests and the regression suite again after the fixes." + note, List.of(), 0);
                    }
                    default -> { }
                }
                requestAdvance(projectId);
            }
            default -> {
                store.setState(projectId, "PAUSED", "Checkpoint " + checkpoint + " was rejected." + note, now);
                transition(p, ProjectState.PAUSED_BLOCKED, "Checkpoint " + checkpoint + " rejected");
            }
        }
    }

    /** Adds a development fix or rework task and counts the cycle (FR-ORC-014). False when the limit paused the project. */
    private boolean fix(UUID projectId, String title, String description, String kind) {
        int cycles = store.incrementFixCycles(projectId);
        int limit = projects.cycleLimit(projectId);
        if (cycles > limit) {
            pauseBlocked(projectId, "The develop→test→fix loop reached its limit of " + limit + " cycles (FR-ORC-014); the Owner "
                    + "decides how to continue (raise the limit in Settings and resume, or stop).");
            return false;
        }
        createTask(projectId, null, kind, Stage.DEVELOPMENT, title, description, List.of(), cycles);
        store.setStage(projectId, Stage.DEVELOPMENT.name(), "IN_PROGRESS", null, clock.instant());
        return true;
    }

    @Override
    @Transactional
    public boolean requestFix(UUID projectId, String title, String description, UUID requestedBy) {
        store.lockProject(projectId);
        if (store.state(projectId).isEmpty()) {
            throw new Errors.Conflict("NOT_RUNNING", "Execution has not started.");
        }
        boolean ok = fix(projectId, title, description, "FIX");
        audit.record(AuditEvent.byUser(requestedBy, "FIX_REQUESTED", projectId, Map.of("title", title, "accepted", ok),
                AuditEvent.Outcome.SUCCESS));
        if (ok) {
            requestAdvance(projectId);
        }
        return ok;
    }

    /** A Developer asked for an architecture change: the Architect assesses it before development continues (BR-24). */
    @Transactional
    public void onArchitectureChange(UUID projectId, String acrKey, String title, String description) {
        store.lockProject(projectId);
        if (store.state(projectId).isEmpty()) {
            return;
        }
        ProjectSummary p = project(projectId);
        if (p.targetScope().contains(Stage.ARCHITECTURE) && !hasAssessment(projectId, acrKey)) {
            createAssessment(projectId, acrKey, title, "A Developer asked for an architecture change (" + acrKey + "):\n"
                    + description);
        }
        requestAdvance(projectId);
    }

    private boolean hasAssessment(UUID projectId, String acrKey) {
        return store.tasks(projectId).stream().anyMatch(t -> "ASSESSMENT".equals(t.kind())
                && t.title().startsWith("Assess " + acrKey + ":") && !Set.of("SUPERSEDED", "CANCELLED").contains(t.status()));
    }

    private void createAssessment(UUID projectId, String acrKey, String title, String description) {
        createTask(projectId, null, "ASSESSMENT", Stage.ARCHITECTURE, "Assess " + acrKey + ": " + title,
                description + "\n\nAssess it, update the affected artifacts if justified, and answer with "
                        + "resolve_architecture_change.", List.of(), 0);
        store.setStage(projectId, Stage.ARCHITECTURE.name(), "IN_PROGRESS", null, clock.instant());
    }

    /**
     * Every open architecture change request has an Architect assessment task, so development does
     * not finish around it (BR-24). Without ARCHITECTURE in scope the Owner decides. Returns false
     * when the engine paused.
     */
    private boolean ensureAssessments(UUID projectId, ProjectSummary p) {
        List<String> open = architecture.openChangeRequests(projectId);
        if (open.isEmpty()) {
            return true;
        }
        if (!p.targetScope().contains(Stage.ARCHITECTURE)) {
            pauseBlocked(projectId, String.join(", ", open) + " ask(s) for an architecture change, but ARCHITECTURE is outside "
                    + "the target scope; the Owner decides (add it to the scope and resume, or decline the request).");
            return false;
        }
        for (String key : open) {
            if (!hasAssessment(projectId, key)) {
                createAssessment(projectId, key, "change request", "A Developer asked for an architecture change (" + key
                        + "); read it with read_architecture (part change_requests).");
            }
        }
        return true;
    }

    // Finish (FR-ORC-006, -015) -------------------------------------------------------------------

    private void finish(UUID projectId) {
        ProjectSummary p = project(projectId);
        Instant now = clock.instant();
        Map<String, Object> summary = deliverySummary(projectId);
        store.insertSummary(projectId, json.writeValueAsString(summary), now);
        store.setState(projectId, "COMPLETED", null, now);
        boolean limited = store.stages(projectId).stream().anyMatch(s -> "NOT_PERFORMED".equals(s.status()));
        if (limited) {
            transition(p, ProjectState.DELIVERED_LIMITED_SCOPE, "Target scope finished; some stages not performed");
        }
        audit.record(AuditEvent.bySystem("EXECUTION_COMPLETED", projectId, Map.of("limitedScope", limited),
                AuditEvent.Outcome.SUCCESS));
    }

    public Map<String, Object> deliverySummary(UUID projectId) {
        ProjectSummary p = project(projectId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("project", p.key() + " — " + p.name());
        m.put("generatedAt", clock.instant().toString());
        m.put("plan", store.activePlan(projectId).map(pl -> "Plan v" + pl.planVersion() + ": " + pl.goal()).orElse("none"));
        List<Map<String, Object>> stages = new ArrayList<>();
        Map<String, StageRow> map = stageMap(projectId);
        for (Stage s : Stage.values()) {
            StageRow r = map.get(s.name());
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("stage", s.name());
            e.put("status", r == null ? "NOT_PERFORMED" : r.status());
            e.put("reason", r == null ? "Never planned." : r.reason());
            stages.add(e);
        }
        m.put("stages", stages);
        m.put("performed", stages.stream().filter(e -> "COMPLETE".equals(e.get("status"))).map(e -> e.get("stage")).toList());
        m.put("notPerformed", stages.stream().filter(e -> !"COMPLETE".equals(e.get("status"))).map(e -> e.get("stage") + ": "
                + (e.get("reason") == null ? e.get("status") : e.get("reason"))).toList());
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (TaskRow t : store.tasks(projectId)) {
            if ("SUPERSEDED".equals(t.status())) {
                continue;
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("task", t.taskKey());
            e.put("kind", t.kind());
            e.put("stage", t.stage());
            e.put("title", t.title());
            e.put("status", t.status());
            e.put("agentSessionId", t.assignedSessionId() == null ? null : t.assignedSessionId().toString());
            tasks.add(e);
        }
        m.put("tasks", tasks);
        m.put("openDefects", defects.openDefects(projectId).stream().map(d -> Map.of("key", d.key(), "title", d.title(),
                "severity", d.severity(), "status", d.status())).toList());
        m.put("openFindings", findings.openFindings(projectId).stream().map(f -> Map.of("key", f.key(), "title", f.title(),
                "severity", f.severity(), "status", f.status(), "tool", f.tool(), "confirmed", f.confirmed())).toList());
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("architecturePackageHash", architecture.artifactCount(projectId) == 0 ? null : architecture.packageHash(projectId));
        evidence.put("implementationPlanHash", plans.implementationPlanHash(projectId).orElse(null));
        evidence.put("repositoryHead", source.headSha(projectId).orElse(null));
        evidence.put("pullRequests", source.pullRequestCount(projectId));
        m.put("evidence", evidence);
        m.put("releaseNote", map.values().stream().anyMatch(s -> "NOT_PERFORMED".equals(s.status()))
                ? "Limited scope: stages were not performed, so the project cannot be marked ready for release (BR-42)."
                : "All stages of the target scope are complete; release evaluation decides readiness.");
        return m;
    }

    // Queries ---------------------------------------------------------------------------------------

    public Optional<StateRow> state(UUID projectId) {
        return store.state(projectId);
    }

    public List<StageRow> stages(UUID projectId) {
        return store.stages(projectId);
    }

    public Optional<Map<String, Object>> latestSummary(UUID projectId) {
        return store.latestSummary(projectId).map(s -> {
            JsonNode n = json.readTree(s.contentJson());
            @SuppressWarnings("unchecked")
            Map<String, Object> m = json.convertValue(n, Map.class);
            return m;
        });
    }

    /** Asks for a ready task to run now (Orchestrator delegate_task); the requester must hold its capability (BR-06). */
    @Transactional
    public String delegate(UUID actorId, UUID projectId, String taskKey) {
        TaskRow t = store.task(projectId, taskKey).orElseThrow(() -> new Errors.NotFound("Task " + taskKey));
        Stage stage = Stage.valueOf(t.stage());
        access.require(AccessRequest.of(actorId, com.aisep.agent.api.AgentRoleOperations.runOperation(PreflightService.ROLES.get(stage)),
                projectId));
        StateRow s = store.state(projectId).orElse(null);
        if (s == null || !"RUNNING".equals(s.status())) {
            throw new Errors.RuleViolation("NOT_RUNNING", "Execution is not running; a user starts it after the pre-flight check.");
        }
        if (!"PENDING".equals(t.status())) {
            return taskKey + " is " + t.status().toLowerCase(java.util.Locale.ROOT) + "; nothing to start.";
        }
        requestAdvance(projectId);
        return taskKey + " is queued; the engine starts it as soon as its dependencies and checkpoints allow.";
    }
}
