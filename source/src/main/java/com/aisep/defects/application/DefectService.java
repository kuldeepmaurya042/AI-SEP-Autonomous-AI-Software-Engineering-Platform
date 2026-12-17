package com.aisep.defects.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.defects.api.DefectQuery;
import com.aisep.defects.api.DefectRaised;
import com.aisep.defects.api.FindingDefects;
import com.aisep.defects.domain.IssueLifecycle.Acting;
import com.aisep.defects.domain.IssueLifecycle.Group;
import com.aisep.defects.domain.IssueLifecycle.Needs;
import com.aisep.defects.domain.IssueLifecycle.Transition;
import com.aisep.defects.domain.IssueLifecycle;
import com.aisep.defects.domain.IssueStatus;
import com.aisep.defects.domain.Severity;
import com.aisep.defects.infrastructure.JdbcDefectStore.DefectRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.Filter;
import com.aisep.defects.infrastructure.JdbcDefectStore.RequestRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.TransitionRow;
import com.aisep.defects.infrastructure.JdbcDefectStore;
import com.aisep.defects.spi.LinkTargets;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.spi.RunObserver;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.scm.api.CommitLookup;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.api.TestQuery;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Defects and their lifecycle (FR-DEF-001..006, FR-TST-009, BR-31; SDD 11.2). Every transition goes
 * through {@link IssueLifecycle}: the actor's group, how it acts (a person or an agent of a role) and
 * what the transition needs. A Developer agent moves a defect up to FIXED and no further; FIXED →
 * RETEST is taken by the platform when a successful build contains the fix commit; RETEST → CLOSED
 * needs a passing re-execution recorded after the fix by a Tester or Security Tester.
 */
@Service
public class DefectService implements DefectQuery, FindingDefects, RunObserver {

    /** A new defect; {@code executionId} pre-fills it from a failed test execution (FR-TST-009). */
    public record NewDefect(@Nullable @Size(max = 300) String title, @Nullable @Size(max = 100_000) String description, @Nullable @Size(max = 64) String severity,
            @Nullable @Size(max = 100_000) String stepsToReproduce, @Nullable @Size(max = 100_000) String expected, @Nullable @Size(max = 100_000) String actual, @Nullable @Size(max = 10_000) String environment,
            @Nullable @Size(max = 500) List<String> requirementKeys, @Nullable UUID executionId, @Nullable UUID assigneeId) {}

    /** What a transition may carry. */
    public record TransitionInput(@Nullable String comment, @Nullable UUID assigneeId, @Nullable String fixCommit,
            @Nullable UUID executionId) {}

    /** The result of a transition request: applied, or waiting for the Owner. */
    public record Outcome(String status, boolean pendingOwner, @Nullable UUID requestId) {}

    public static final Set<String> LINK_TYPES_ACCEPTED = Set.of("REQUIREMENT", "TEST_CASE", "EXECUTION", "COMMIT", "RUN",
            "FINDING");

    private final JdbcDefectStore store;
    private final TestQuery tests;
    private final BaselineQuery baselines;
    private final CommitLookup commits;
    private final SandboxRuns runs;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final Clock clock;
    private final org.springframework.beans.factory.ObjectProvider<LinkTargets> linkTargets;

    DefectService(JdbcDefectStore store, TestQuery tests, BaselineQuery baselines, CommitLookup commits, SandboxRuns runs,
            AccessDecisions access, AuditRecorder audit, ApplicationEventPublisher events, JsonMapper json, Clock clock,
            org.springframework.beans.factory.ObjectProvider<LinkTargets> linkTargets) {
        this.linkTargets = linkTargets;
        this.store = store;
        this.tests = tests;
        this.baselines = baselines;
        this.commits = commits;
        this.runs = runs;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.events = events;
        this.clock = clock;
    }

    private static String text(@Nullable String s, String field, int max, boolean required) {
        String v = s == null ? "" : s.strip();
        if ((required && v.isEmpty()) || v.length() > max) {
            throw new Errors.BadRequest("INVALID_" + field.toUpperCase(Locale.ROOT).replace(' ', '_'),
                    "Give " + field + " of " + (required ? "1" : "0") + " to " + max + " characters.");
        }
        return v;
    }

    private static Severity severity(@Nullable String s) {
        try {
            return Severity.valueOf(s == null ? "" : s.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_SEVERITY", "The severity must be one of " + List.of(Severity.values()) + ".");
        }
    }

    private boolean may(UUID actor, Operation op, UUID project) {
        return access.wouldAllow(AccessRequest.of(actor, op, project));
    }

    /** The groups this actor may act in on this project. */
    Set<Group> groups(UUID actor, Acting acting, UUID project) {
        if (acting == Acting.SYSTEM) {
            return Set.of(Group.SYSTEM);
        }
        return IssueLifecycle.groups(acting, may(actor, Operation.DEFECT_RAISE, project), may(actor, Operation.DEFECT_FIX, project),
                may(actor, Operation.DEFECT_VERIFY, project), acting == Acting.HUMAN && may(actor, Operation.DEFECT_OWNER_DECIDE,
                        project));
    }

    private void requireGroup(UUID actor, Group group, UUID project) {
        switch (group) {
            case TRIAGE -> {
                if (!may(actor, Operation.DEFECT_RAISE, project)) {
                    access.require(AccessRequest.of(actor, Operation.DEFECT_OWNER_DECIDE, project));
                } else {
                    access.require(AccessRequest.of(actor, Operation.DEFECT_RAISE, project));
                }
            }
            case DEVELOPER -> access.require(AccessRequest.of(actor, Operation.DEFECT_FIX, project));
            case VERIFY -> access.require(AccessRequest.of(actor, Operation.DEFECT_VERIFY, project));
            case OWNER -> access.require(AccessRequest.of(actor, Operation.DEFECT_OWNER_DECIDE, project));
            case SYSTEM -> throw new IllegalStateException("System transitions are taken by the platform only");
        }
    }

    // Creating -----------------------------------------------------------------------------------------

    /** Raises a defect (DEFECT_RAISE); from a failed execution it is pre-filled and linked (FR-TST-009). */
    @Transactional
    public DefectRow create(UUID actorId, Acting acting, UUID projectId, NewDefect in, @Nullable UUID sessionId,
            @Nullable UUID jobId) {
        return create(actorId, acting, projectId, in, sessionId, jobId, null);
    }

    /** Raises a defect for a confirmed security finding: source SECURITY_FINDING, linked to the finding (FR-SCN-006). */
    @Override
    @Transactional
    public String raiseForFinding(UUID actorId, @Nullable String agentRole, UUID projectId, String findingKey, String title,
            String severity, String description, String stepsToReproduce, @Nullable UUID sessionId, @Nullable UUID jobId) {
        Acting acting = agentRole == null ? Acting.HUMAN : switch (agentRole) {
            case "SECURITY_TESTER" -> Acting.SECURITY_TESTER_AGENT;
            case "TESTER" -> Acting.TESTER_AGENT;
            default -> Acting.DEVELOPER_AGENT;
        };
        for (DefectRow d : store.defects(projectId, new Filter(null, null, null, null))) {
            if (store.links(d.id()).stream().anyMatch(l -> "FINDING".equals(l.linkType()) && l.target().equals(findingKey))
                    && IssueStatus.OPEN.contains(IssueStatus.valueOf(d.status()))) {
                throw new Errors.Conflict("DEFECT_EXISTS", findingKey + " already has the open defect " + d.defectKey() + ".");
            }
        }
        return create(actorId, acting, projectId, new NewDefect(title, description, severity, stepsToReproduce, null, null, null,
                null, null, null), sessionId, jobId, findingKey).defectKey();
    }

    private DefectRow create(UUID actorId, Acting acting, UUID projectId, NewDefect in, @Nullable UUID sessionId,
            @Nullable UUID jobId, @Nullable String findingKey) {
        if (acting == Acting.DEVELOPER_AGENT) {
            throw new Errors.RuleViolation("ROLE_CANNOT_RAISE", "The Developer agent does not raise defects; a Tester does.");
        }
        access.require(AccessRequest.of(actorId, Operation.DEFECT_RAISE, projectId));
        TestQuery.ExecutionInfo exec = null;
        if (in.executionId() != null) {
            exec = tests.execution(in.executionId()).filter(e -> e.projectId().equals(projectId))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_EXECUTION", "The execution is not part of this project."));
            if (!Set.of("FAIL", "BLOCKED").contains(exec.status())) {
                throw new Errors.BadRequest("EXECUTION_NOT_FAILED", "Defects are raised from failed or blocked executions; this one is "
                        + exec.status() + ".");
            }
        }
        String title = exec != null && (in.title() == null || in.title().isBlank())
                ? exec.caseKey() + " fails: " + exec.caseTitle() : in.title();
        Severity sev = severity(in.severity());
        Set<String> reqKeys = new LinkedHashSet<>(in.requirementKeys() == null ? List.of() : in.requirementKeys());
        if (exec != null) {
            reqKeys.addAll(exec.requirementKeys());
        }
        Set<String> known = new java.util.HashSet<>();
        baselines.approved(projectId).ifPresent(b -> b.requirements().forEach(r -> known.add(r.key())));
        for (String k : reqKeys) {
            if (!known.contains(k)) {
                throw new Errors.BadRequest("UNKNOWN_REQUIREMENT", k + " is not a requirement of the approved baseline.");
            }
        }
        String steps = in.stepsToReproduce();
        String expected = in.expected();
        if (exec != null) {
            TestQuery.CaseInfo c = tests.testCase(exec.caseId()).orElseThrow();
            if (steps == null || steps.isBlank()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < c.steps().size(); i++) {
                    sb.append(i + 1).append(". ").append(c.steps().get(i)).append('\n');
                }
                steps = sb.toString().strip();
            }
            if (expected == null || expected.isBlank()) {
                expected = c.expected();
            }
        }
        store.lockProject(projectId);
        Instant now = clock.instant();
        DefectRow d = new DefectRow(Ids.newId(), projectId, String.format("DEF-%04d", store.nextNumber(projectId)),
                text(title, "a title", 300, true), text(in.description(), "a description", 20_000, false), sev.name(), "NEW",
                text(steps, "steps to reproduce", 20_000, false), text(expected, "the expected result", 5000, false),
                text(in.actual() == null || in.actual().isBlank() ? exec == null ? "" : exec.actual() : in.actual(),
                        "the actual result", 20_000, false),
                text(in.environment() == null || in.environment().isBlank() ? exec == null ? "" : exec.environment()
                        : in.environment(), "an environment", 500, false),
                findingKey != null ? "SECURITY_FINDING" : exec == null ? "MANUAL" : "TEST_EXECUTION", null, null, null, actorId,
                sessionId, now, now, 1);
        store.insert(d);
        transitionRecord(d, null, "NEW", actorId, acting, jobId, sessionId, "Raised", Map.of());
        for (String k : reqKeys) {
            store.addLink(d.id(), "REQUIREMENT", k, "", actorId, now);
        }
        if (findingKey != null) {
            store.addLink(d.id(), "FINDING", findingKey, "Security finding", actorId, now);
        }
        if (exec != null) {
            store.addLink(d.id(), "TEST_CASE", exec.caseKey(), exec.caseTitle(), actorId, now);
            store.addLink(d.id(), "EXECUTION", exec.id().toString(), exec.status() + " " + exec.label() + " "
                    + exec.executedAt(), actorId, now);
            if (exec.sandboxRunId() != null) {
                store.addLink(d.id(), "RUN", exec.sandboxRunId().toString(), "Sandbox run with the report evidence", actorId, now);
            }
            if (exec.commitSha() != null) {
                store.addLink(d.id(), "COMMIT", exec.commitSha(), "Tested commit", actorId, now);
            }
        }
        audit.record(AuditEvent.byUser(actorId, "DEFECT_RAISED", projectId, Map.of("defect", d.defectKey(), "severity", sev.name(),
                "source", d.source()), AuditEvent.Outcome.SUCCESS));
        events.publishEvent(new DefectRaised(projectId, d.id(), d.defectKey(), d.title(), d.severity(), d.source(), actorId));
        if (in.assigneeId() != null) {
            transition(actorId, acting, d.id(), "ASSIGNED", new TransitionInput("Assigned when raised", in.assigneeId(), null, null),
                    sessionId, jobId);
        }
        return store.defect(d.id()).orElseThrow();
    }

    /** Edits the description fields (DEFECT_RAISE); status changes only through transitions. */
    @Transactional
    public DefectRow update(UUID actorId, UUID defectId, long expectedVersion, @Nullable String title, @Nullable String description,
            @Nullable String severity, @Nullable String steps, @Nullable String expected, @Nullable String actual,
            @Nullable String environment) {
        DefectRow d = store.defectForUpdate(defectId).orElseThrow(() -> new Errors.NotFound("The defect"));
        access.require(AccessRequest.of(actorId, Operation.DEFECT_RAISE, d.projectId()));
        if (d.version() != expectedVersion) {
            throw new Errors.Conflict("STALE_VERSION",
                    "The defect was changed by someone else since you opened it. Reload it and apply your change again.");
        }
        store.updateFields(d.id(), title == null ? d.title() : text(title, "a title", 300, true),
                description == null ? d.description() : text(description, "a description", 20_000, false),
                severity == null ? d.severity() : severity(severity).name(),
                steps == null ? d.stepsToReproduce() : text(steps, "steps to reproduce", 20_000, false),
                expected == null ? d.expected() : text(expected, "the expected result", 5000, false),
                actual == null ? d.actual() : text(actual, "the actual result", 20_000, false),
                environment == null ? d.environment() : text(environment, "an environment", 500, false), clock.instant());
        audit.record(AuditEvent.byUser(actorId, "DEFECT_UPDATED", d.projectId(), Map.of("defect", d.defectKey()),
                AuditEvent.Outcome.SUCCESS));
        return store.defect(defectId).orElseThrow();
    }

    // Transitions --------------------------------------------------------------------------------------

    /**
     * Takes a transition, or records a request for the Owner when a Tester proposes deferral or risk
     * acceptance (FR-DEF-005).
     */
    @Transactional
    public Outcome transition(UUID actorId, Acting acting, UUID defectId, String to, TransitionInput in, @Nullable UUID sessionId,
            @Nullable UUID jobId) {
        DefectRow d = store.defectForUpdate(defectId).orElseThrow(() -> new Errors.NotFound("The defect"));
        IssueStatus from = IssueStatus.valueOf(d.status());
        IssueStatus target;
        try {
            target = IssueStatus.valueOf(to == null ? "" : to.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_STATUS", "Unknown status " + to + ".");
        }
        Transition t = IssueLifecycle.find(from, target).orElseThrow(() -> new Errors.RuleViolation("TRANSITION_NOT_ALLOWED",
                d.defectKey() + " cannot go from " + from + " to " + target + "; allowed: "
                        + IssueLifecycle.from(from).stream().map(x -> x.to().name()).toList() + "."));
        Set<Group> groups = groups(actorId, acting, d.projectId());
        if (t.group() == Group.SYSTEM) {
            throw new Errors.RuleViolation("SYSTEM_TRANSITION", from + " → " + target + " is taken by the platform when a successful "
                    + "build contains the fix commit.");
        }
        if (!groups.contains(t.group())) {
            if (IssueLifecycle.requestable(t, groups) && acting != Acting.DEVELOPER_AGENT) {
                return requestOwner(actorId, d, target, in.comment(), sessionId);
            }
            if (acting == Acting.DEVELOPER_AGENT) {
                throw new Errors.RuleViolation("ROLE_CANNOT_TRANSITION", "The Developer agent moves defects only from ASSIGNED to "
                        + "IN_PROGRESS and to FIXED; " + from + " → " + target + " is for a Tester or the Owner (BR-31).");
            }
            requireGroup(actorId, t.group(), d.projectId());
            throw new Errors.RuleViolation("ROLE_CANNOT_TRANSITION", "Agents do not take Owner decisions.");
        }
        requireGroup(actorId, t.group(), d.projectId());
        return apply(actorId, acting, d, t, in, sessionId, jobId);
    }

    private Outcome apply(@Nullable UUID actorId, Acting acting, DefectRow d, Transition t, TransitionInput in,
            @Nullable UUID sessionId, @Nullable UUID jobId) {
        UUID assignee = d.assigneeId();
        String fixCommit = d.fixCommit();
        Instant fixedAt = d.fixedAt();
        Map<String, Object> evidence = new LinkedHashMap<>();
        String comment = in.comment() == null ? "" : in.comment().strip();
        Instant now = clock.instant();
        switch (t.needs()) {
            case ASSIGNEE -> {
                if (in.assigneeId() == null) {
                    throw new Errors.BadRequest("ASSIGNEE_REQUIRED", "Name the Developer the defect is assigned to.");
                }
                if (!may(in.assigneeId(), Operation.DEFECT_FIX, d.projectId())) {
                    throw new Errors.BadRequest("ASSIGNEE_CANNOT_FIX", "The assignee must be a project member holding the DEVELOPER "
                            + "capability.");
                }
                assignee = in.assigneeId();
                evidence.put("assignee", assignee.toString());
            }
            case COMMENT, JUSTIFICATION -> {
                if (comment.isEmpty()) {
                    throw new Errors.BadRequest("COMMENT_REQUIRED", t.needs() == Needs.JUSTIFICATION
                            ? "Give the justification for " + t.to() + "." : "Say why.");
                }
            }
            case FIX_COMMIT -> {
                String sha = in.fixCommit() == null ? "" : in.fixCommit().strip().toLowerCase(Locale.ROOT);
                fixCommit = commits.resolve(d.projectId(), sha).orElseThrow(() -> new Errors.BadRequest("UNKNOWN_COMMIT",
                        "Give the fix commit; " + (sha.isEmpty() ? "none was given" : sha + " is not in the project's repository")
                                + "."));
                fixedAt = now;
                evidence.put("fixCommit", fixCommit);
                store.addLink(d.id(), "COMMIT", fixCommit, "Fix commit", actorId, now);
            }
            case PASSING_RETEST, FAILING_RETEST -> {
                boolean passing = t.needs() == Needs.PASSING_RETEST;
                if (in.executionId() == null) {
                    throw new Errors.BadRequest("EXECUTION_REQUIRED", "Give the re-execution that " + (passing ? "passed" : "failed")
                            + " after the fix.");
                }
                TestQuery.ExecutionInfo e = tests.execution(in.executionId()).filter(x -> x.projectId().equals(d.projectId()))
                        .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_EXECUTION", "The execution is not part of this project."));
                if (!(passing ? "PASS" : "FAIL").equals(e.status())) {
                    throw new Errors.BadRequest("WRONG_RESULT", "The execution " + (passing ? "did not pass" : "did not fail")
                            + " (it is " + e.status() + ").");
                }
                if ("AI-HEURISTIC".equals(e.label()) || "DEVELOPER".equals(e.purpose())) {
                    throw new Errors.BadRequest("NOT_RETEST_EVIDENCE", "Only Tester or Security Tester executions count as retest "
                            + "evidence; AI heuristic reviews and developer runs do not (BR-31).");
                }
                if (d.fixedAt() == null || !e.executedAt().isAfter(d.fixedAt())) {
                    throw new Errors.BadRequest("RETEST_TOO_OLD", "The execution must be recorded after the fix (" + d.fixedAt()
                            + ").");
                }
                boolean linked = store.links(d.id()).stream().anyMatch(l -> "TEST_CASE".equals(l.linkType())
                        && l.target().equals(e.caseKey()));
                if (!linked) {
                    throw new Errors.BadRequest("CASE_NOT_LINKED", e.caseKey() + " is not linked to " + d.defectKey()
                            + "; link the test case that verifies the defect first.");
                }
                evidence.put("execution", e.id().toString());
                evidence.put("case", e.caseKey());
                evidence.put("label", e.label());
                evidence.put("executedAt", e.executedAt().toString());
                store.addLink(d.id(), "EXECUTION", e.id().toString(), (passing ? "Passing" : "Failing") + " retest " + e.executedAt(),
                        actorId, now);
                if (!passing) {
                    fixCommit = null;
                    fixedAt = null;
                }
            }
            case NOTHING, BUILD_WITH_FIX -> {
                // nothing to check here; BUILD_WITH_FIX is checked by the caller
            }
        }
        if (t.to() == IssueStatus.REOPENED) {
            fixCommit = null;
            fixedAt = null;
        }
        store.updateStatus(d.id(), t.to().name(), assignee, fixCommit, fixedAt, now);
        transitionRecord(d, d.status(), t.to().name(), actorId, acting, jobId, sessionId, comment, evidence);
        if (t.to() == IssueStatus.DEFERRED || t.to() == IssueStatus.ACCEPTED_RISK) {
            store.pendingRequest(d.id()).ifPresent(r -> store.decideRequest(r.id(), "WITHDRAWN", actorId,
                    "Decided directly by the Owner", now));
        }
        if (t.to() == IssueStatus.FIXED) {
            String commit = fixCommit;
            DefectRow fixed = store.defect(d.id()).orElseThrow();
            for (SandboxRuns.RunInfo run : runs.recentRuns(d.projectId())) {
                if (containsFix(run, d.projectId(), commit)) {
                    retest(fixed, run);
                    return new Outcome("RETEST", false, null);
                }
            }
        }
        return new Outcome(t.to().name(), false, null);
    }

    private void transitionRecord(DefectRow d, @Nullable String from, String to, @Nullable UUID actorId, Acting acting,
            @Nullable UUID jobId, @Nullable UUID sessionId, String comment, Map<String, Object> evidence) {
        String kind = acting == Acting.HUMAN ? "HUMAN" : acting == Acting.SYSTEM ? "SYSTEM" : "AGENT";
        String role = switch (acting) {
            case DEVELOPER_AGENT -> "DEVELOPER";
            case TESTER_AGENT -> "TESTER";
            case SECURITY_TESTER_AGENT -> "SECURITY_TESTER";
            default -> null;
        };
        store.insertTransition(new TransitionRow(Ids.newId(), "DEFECT", d.id(), d.projectId(), from, to, actorId, kind, role, jobId,
                sessionId, comment, json.writeValueAsString(evidence), clock.instant()));
        if (from != null) {
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("defect", d.defectKey());
            target.put("from", from);
            target.put("to", to);
            audit.record(new AuditEvent(actorId, kind.equals("HUMAN") ? AuditEvent.ActorType.USER : AuditEvent.ActorType.SYSTEM,
                    "DEFECT_TRANSITION", d.projectId(), target, AuditEvent.Outcome.SUCCESS));
        }
    }

    // Owner requests (FR-DEF-005) ----------------------------------------------------------------------

    private Outcome requestOwner(UUID actorId, DefectRow d, IssueStatus target, @Nullable String justification,
            @Nullable UUID sessionId) {
        access.require(AccessRequest.of(actorId, Operation.DEFECT_RAISE, d.projectId()));
        String j = text(justification, "a justification", 5000, true);
        if (store.pendingRequest(d.id()).isPresent()) {
            throw new Errors.Conflict("REQUEST_PENDING", d.defectKey() + " already has a request waiting for the Owner.");
        }
        UUID id = Ids.newId();
        store.insertRequest(new RequestRow(id, d.id(), d.projectId(), target.name(), j, actorId, sessionId, "PENDING", null, null,
                clock.instant(), null));
        audit.record(AuditEvent.byUser(actorId, "DEFECT_OWNER_REQUESTED", d.projectId(), Map.of("defect", d.defectKey(),
                "to", target.name()), AuditEvent.Outcome.SUCCESS));
        return new Outcome(d.status(), true, id);
    }

    /** The Owner approves or rejects a request; approval takes the transition (DEFECT_OWNER_DECIDE). */
    @Transactional
    public Outcome decideRequest(UUID actorId, UUID defectId, boolean approve, @Nullable String comment) {
        DefectRow d = store.defectForUpdate(defectId).orElseThrow(() -> new Errors.NotFound("The defect"));
        access.require(AccessRequest.of(actorId, Operation.DEFECT_OWNER_DECIDE, d.projectId()));
        RequestRow r = store.pendingRequest(defectId).orElseThrow(() -> new Errors.Conflict("NO_REQUEST",
                d.defectKey() + " has no request waiting for the Owner."));
        Instant now = clock.instant();
        if (!approve) {
            store.decideRequest(r.id(), "REJECTED", actorId, text(comment, "a reason", 5000, true), now);
            audit.record(AuditEvent.byUser(actorId, "DEFECT_OWNER_REJECTED", d.projectId(), Map.of("defect", d.defectKey()),
                    AuditEvent.Outcome.SUCCESS));
            return new Outcome(d.status(), false, r.id());
        }
        Transition t = IssueLifecycle.find(IssueStatus.valueOf(d.status()), IssueStatus.valueOf(r.targetStatus()))
                .orElseThrow(() -> new Errors.Conflict("STALE_REQUEST", d.defectKey() + " is no longer NEW; the request lapses."));
        store.decideRequest(r.id(), "APPROVED", actorId, comment, now);
        String c = "Approved by the Owner: " + r.justification() + (comment == null || comment.isBlank() ? "" : " — " + comment);
        return apply(actorId, Acting.HUMAN, d, t, new TransitionInput(c, null, null, null), null, null);
    }

    // Links (FR-DEF-003) -------------------------------------------------------------------------------

    @Transactional
    public void addLink(UUID actorId, UUID defectId, String type, String target) {
        DefectRow d = store.defect(defectId).orElseThrow(() -> new Errors.NotFound("The defect"));
        if (!may(actorId, Operation.DEFECT_RAISE, d.projectId())) {
            access.require(AccessRequest.of(actorId, Operation.DEFECT_FIX, d.projectId()));
        }
        String t = type == null ? "" : type.strip().toUpperCase(Locale.ROOT);
        String v = target == null ? "" : target.strip();
        String label = "";
        switch (t) {
            case "REQUIREMENT" -> {
                boolean known = baselines.approved(d.projectId()).map(b -> b.requirements().stream().anyMatch(r -> r.key().equals(v)))
                        .orElse(false);
                if (!known) {
                    throw new Errors.BadRequest("UNKNOWN_REQUIREMENT", v + " is not a requirement of the approved baseline.");
                }
            }
            case "TEST_CASE" -> label = tests.caseByKey(d.projectId(), v).map(TestQuery.CaseInfo::title)
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_CASE", v + " is not a test case of this project."));
            case "EXECUTION" -> {
                TestQuery.ExecutionInfo e;
                try {
                    e = tests.execution(UUID.fromString(v)).filter(x -> x.projectId().equals(d.projectId())).orElse(null);
                } catch (IllegalArgumentException ex) {
                    e = null;
                }
                if (e == null) {
                    throw new Errors.BadRequest("UNKNOWN_EXECUTION", "The execution is not part of this project.");
                }
                label = e.caseKey() + " " + e.status();
            }
            case "COMMIT" -> {
                String sha = commits.resolve(d.projectId(), v.toLowerCase(Locale.ROOT)).orElseThrow(() -> new Errors.BadRequest(
                        "UNKNOWN_COMMIT", v + " is not in the project's repository."));
                store.addLink(d.id(), t, sha, "", actorId, clock.instant());
                return;
            }
            case "RUN" -> {
                SandboxRuns.RunInfo run;
                try {
                    run = runs.run(UUID.fromString(v)).filter(x -> x.projectId().equals(d.projectId())).orElse(null);
                } catch (IllegalArgumentException ex) {
                    run = null;
                }
                if (run == null) {
                    throw new Errors.BadRequest("UNKNOWN_RUN", "The run is not part of this project.");
                }
                label = run.kind() + " " + run.outcome();
            }
            case "FINDING" -> {
                LinkTargets resolver = linkTargets.orderedStream().filter(r -> "FINDING".equals(r.linkType())).findFirst()
                        .orElseThrow(() -> new Errors.RuleViolation("LINK_NOT_YET", "Finding links need the security testing module."));
                String key = v.toUpperCase(Locale.ROOT);
                label = resolver.resolve(d.projectId(), key).orElseThrow(() -> new Errors.BadRequest("UNKNOWN_FINDING",
                        v + " is not a security finding of this project."));
                store.addLink(d.id(), t, key, label, actorId, clock.instant());
                return;
            }
            case "RELEASE" -> {
                LinkTargets resolver = linkTargets.orderedStream().filter(r -> "RELEASE".equals(r.linkType())).findFirst()
                        .orElseThrow(() -> new Errors.RuleViolation("LINK_NOT_YET", "Release links need the release module."));
                String key = v.toUpperCase(Locale.ROOT);
                label = resolver.resolve(d.projectId(), key).orElseThrow(() -> new Errors.BadRequest("UNKNOWN_RELEASE",
                        v + " is not a release of this project."));
                store.addLink(d.id(), t, key, label, actorId, clock.instant());
                return;
            }
            default -> throw new Errors.BadRequest("INVALID_LINK", "Link types are " + LINK_TYPES_ACCEPTED + ".");
        }
        store.addLink(d.id(), t, v, label, actorId, clock.instant());
    }

    // FIXED → RETEST when a successful build contains the fix (SDD 11.2) ------------------------------

    private boolean containsFix(SandboxRuns.RunInfo run, UUID projectId, @Nullable String fixCommit) {
        if (fixCommit == null || !"BUILD".equals(run.kind()) || !"FINISHED".equals(run.status()) || !"EXITED".equals(run.outcome())
                || run.exitCode() == null || run.exitCode() != 0 || run.commitSha() == null) {
            return false;
        }
        String sha = run.commitSha().replace("+changes", "");
        return commits.contains(projectId, sha, fixCommit);
    }

    private void retest(DefectRow d, SandboxRuns.RunInfo run) {
        Transition t = IssueLifecycle.find(IssueStatus.FIXED, IssueStatus.RETEST).orElseThrow();
        store.updateStatus(d.id(), t.to().name(), d.assigneeId(), d.fixCommit(), d.fixedAt(), clock.instant());
        transitionRecord(d, "FIXED", "RETEST", null, Acting.SYSTEM, run.jobId(), null,
                "Build run " + run.id() + " succeeded on " + run.commitSha() + ", which contains the fix commit",
                Map.of("run", run.id().toString(), "commit", run.commitSha(), "fixCommit", d.fixCommit()));
    }

    @Override
    @Transactional
    public @Nullable String runFinished(UUID runId) {
        SandboxRuns.RunInfo run = runs.run(runId).orElse(null);
        if (run == null || !"BUILD".equals(run.kind())) {
            return null;
        }
        List<String> moved = new ArrayList<>();
        for (DefectRow d : store.byStatus(run.projectId(), "FIXED")) {
            if (containsFix(run, run.projectId(), d.fixCommit())) {
                retest(store.defectForUpdate(d.id()).orElseThrow(), run);
                moved.add(d.defectKey());
            }
        }
        return moved.isEmpty() ? null : "ready for retest: " + String.join(", ", moved);
    }

    // Queries ------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<DefectRow> list(UUID projectId, Filter filter) {
        return store.defects(projectId, filter);
    }

    @Transactional(readOnly = true)
    public DefectRow byKey(UUID projectId, String key) {
        return store.defectByKey(projectId, key == null ? "" : key.strip().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new Errors.NotFound("Defect " + key));
    }

    @Transactional(readOnly = true)
    public DefectRow defect(UUID defectId) {
        return store.defect(defectId).orElseThrow(() -> new Errors.NotFound("The defect"));
    }

    @Transactional(readOnly = true)
    public List<JdbcDefectStore.LinkRow> links(UUID defectId) {
        return store.links(defectId);
    }

    @Transactional(readOnly = true)
    public List<TransitionRow> history(UUID defectId) {
        return store.transitions("DEFECT", defectId);
    }

    @Transactional(readOnly = true)
    public List<RequestRow> requests(UUID defectId) {
        return store.requests(defectId);
    }

    /** The transitions the user could take or request now, for the UI (FR-PRM-006). */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> available(UUID actorId, DefectRow d) {
        Set<Group> groups = groups(actorId, Acting.HUMAN, d.projectId());
        boolean pending = store.pendingRequest(d.id()).isPresent();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Transition t : IssueLifecycle.from(IssueStatus.valueOf(d.status()))) {
            if (groups.contains(t.group())) {
                out.add(Map.of("to", t.to().name(), "needs", t.needs().name(), "request", false));
            } else if (IssueLifecycle.requestable(t, groups) && !pending) {
                out.add(Map.of("to", t.to().name(), "needs", t.needs().name(), "request", true));
            }
        }
        return out;
    }

    /** Executions that could close or reopen a defect in RETEST: Tester re-executions of linked cases after the fix. */
    @Transactional(readOnly = true)
    public List<TestQuery.ExecutionInfo> retestCandidates(DefectRow d) {
        if (!"RETEST".equals(d.status()) || d.fixedAt() == null) {
            return List.of();
        }
        List<TestQuery.ExecutionInfo> out = new ArrayList<>();
        for (JdbcDefectStore.LinkRow l : store.links(d.id())) {
            if ("TEST_CASE".equals(l.linkType())) {
                tests.executions(d.projectId(), l.target()).stream().filter(e -> Set.of("PASS", "FAIL").contains(e.status())
                        && !"AI-HEURISTIC".equals(e.label()) && !"DEVELOPER".equals(e.purpose())
                        && e.executedAt().isAfter(d.fixedAt())).forEach(out::add);
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<OpenDefect> openDefects(UUID projectId) {
        List<String> open = EnumSet.copyOf(IssueStatus.OPEN).stream().map(Enum::name).toList();
        return store.defects(projectId, new Filter(open, null, null, null)).stream()
                .map(d -> new OpenDefect(d.defectKey(), d.title(), d.severity(), d.status())).toList();
    }
}
