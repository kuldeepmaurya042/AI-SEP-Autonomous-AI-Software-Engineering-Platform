package com.aisep.securitytesting.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.defects.api.FindingDefects;
import com.aisep.defects.api.IssueHistory;
import com.aisep.defects.domain.IssueLifecycle;
import com.aisep.defects.domain.IssueLifecycle.Acting;
import com.aisep.defects.domain.IssueLifecycle.Group;
import com.aisep.defects.domain.IssueLifecycle.Needs;
import com.aisep.defects.domain.IssueLifecycle.Transition;
import com.aisep.defects.domain.IssueStatus;
import com.aisep.defects.domain.Severity;
import com.aisep.defects.spi.LinkTargets;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.spi.RunObserver;
import com.aisep.scm.api.CommitLookup;
import com.aisep.securitytesting.api.FindingQuery;
import com.aisep.securitytesting.api.SecurityFindingsRaised;
import com.aisep.securitytesting.domain.NormalizedFinding;
import com.aisep.securitytesting.domain.ReviewCategory;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.FindingRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.Filter;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.RequestRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.api.TestQuery;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security findings (FR-SCN-004..007): recorded from scan reports or AI review, deduplicated by
 * fingerprint, moved through the shared issue lifecycle (SRS 6.4) and verified by re-running the
 * originating check. AI review findings stay {@code AI_REVIEW} until confirmed with evidence and
 * cannot be fixed before that (FR-SCN-005).
 */
@Service
public class FindingService implements FindingQuery, LinkTargets, RunObserver {

    /** Who acts: a person ({@code agentRole} null) or an agent session of a role. */
    public record Actor(UUID userId, @Nullable String agentRole, @Nullable UUID sessionId, @Nullable UUID jobId) {
        public static Actor human(UUID userId) {
            return new Actor(userId, null, null, null);
        }

        Acting acting() {
            if (agentRole == null) {
                return Acting.HUMAN;
            }
            return switch (agentRole) {
                case "DEVELOPER" -> Acting.DEVELOPER_AGENT;
                case "SECURITY_TESTER" -> Acting.SECURITY_TESTER_AGENT;
                case "TESTER" -> Acting.TESTER_AGENT;
                default -> throw new Errors.RuleViolation("ROLE_CANNOT_ACT", "The " + agentRole + " agent does not work on findings.");
            };
        }

        String kind() {
            return agentRole == null ? "HUMAN" : "AGENT";
        }
    }

    /** What a transition may carry: verification evidence is a scan, a sandbox run or a test execution. */
    public record TransitionInput(@Nullable String comment, @Nullable UUID assigneeId, @Nullable String fixCommit,
            @Nullable UUID scanId, @Nullable UUID runId, @Nullable UUID executionId) {}

    public record Outcome(String status, boolean pendingOwner, @Nullable UUID requestId) {}

    /** The result of recording a scan's findings. */
    public record Recorded(int total, List<String> created, List<String> seenAgain, List<String> reopened, List<String> closed) {}

    private final JdbcSecurityStore store;
    private final IssueHistory history;
    private final FindingDefects defects;
    private final TestQuery tests;
    private final SandboxRuns runs;
    private final CommitLookup commits;
    private final AccessDecisions access;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final Clock clock;

    FindingService(JdbcSecurityStore store, IssueHistory history, FindingDefects defects, TestQuery tests, SandboxRuns runs,
            CommitLookup commits, AccessDecisions access, AuditRecorder audit, ApplicationEventPublisher events, JsonMapper json,
            Clock clock) {
        this.store = store;
        this.history = history;
        this.defects = defects;
        this.tests = tests;
        this.runs = runs;
        this.commits = commits;
        this.access = access;
        this.audit = audit;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    private boolean may(UUID user, Operation op, UUID project) {
        return access.wouldAllow(AccessRequest.of(user, op, project));
    }

    private Set<Group> groups(Actor a, UUID project) {
        Acting acting = a.acting();
        return IssueLifecycle.groups(acting, may(a.userId(), Operation.FINDING_TRIAGE, project), may(a.userId(), Operation.DEFECT_FIX,
                project), may(a.userId(), Operation.FINDING_TRIAGE, project), acting == Acting.HUMAN
                        && may(a.userId(), Operation.DEFECT_OWNER_DECIDE, project));
    }

    private void requireGroup(UUID user, Group group, UUID project) {
        switch (group) {
            case TRIAGE -> {
                if (may(user, Operation.FINDING_TRIAGE, project)) {
                    access.require(AccessRequest.of(user, Operation.FINDING_TRIAGE, project));
                } else {
                    access.require(AccessRequest.of(user, Operation.DEFECT_OWNER_DECIDE, project));
                }
            }
            case DEVELOPER -> access.require(AccessRequest.of(user, Operation.DEFECT_FIX, project));
            case VERIFY -> access.require(AccessRequest.of(user, Operation.FINDING_TRIAGE, project));
            case OWNER -> access.require(AccessRequest.of(user, Operation.DEFECT_OWNER_DECIDE, project));
            case SYSTEM -> throw new IllegalStateException("System transitions are taken by the platform only");
        }
    }

    private List<Map<String, Object>> evidence(FindingRow f) {
        return json.readValue(f.evidenceJson(), new TypeReference<List<Map<String, Object>>>() {});
    }

    private String withEvidence(FindingRow f, Map<String, Object> item) {
        List<Map<String, Object>> ev = new ArrayList<>(evidence(f));
        ev.add(item);
        while (ev.size() > 20) {
            ev.remove(0);
        }
        return json.writeValueAsString(ev);
    }

    private void record(FindingRow f, @Nullable String from, String to, @Nullable Actor a, String comment, Map<String, Object> ev) {
        history.recordFinding(f.id(), f.projectId(), from, to, a == null ? null : a.userId(), a == null ? "SYSTEM" : a.kind(),
                a == null ? null : a.agentRole(), a == null ? null : a.jobId(), a == null ? null : a.sessionId(), comment, ev);
    }

    // From scans ---------------------------------------------------------------------------------------

    /**
     * Records the findings of an ingested scan: new fingerprints become NEW findings, known ones are
     * marked seen. When this scan re-runs the originating check of a finding in RETEST, the finding
     * closes if the check no longer reports it and reopens if it does (FR-SCN-007); a CLOSED finding
     * reported again reopens as a regression.
     */
    @Transactional
    public Recorded recordFromScan(ScanRow scan, List<NormalizedFinding> found, @Nullable String reportName) {
        store.lockProject(scan.projectId());
        Instant now = clock.instant();
        Actor requester = new Actor(scan.requestedBy(), scan.agentSessionId() == null ? null : "SECURITY_TESTER",
                scan.agentSessionId(), scan.jobId());
        List<String> created = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        List<String> reopened = new ArrayList<>();
        List<String> closed = new ArrayList<>();
        List<String> raisedKeys = new ArrayList<>();
        List<String> raisedTitles = new ArrayList<>();
        Set<String> fingerprints = new HashSet<>();
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("scan", scan.id().toString());
        ev.put("tool", scan.tool());
        if (scan.sandboxRunId() != null) {
            ev.put("run", scan.sandboxRunId().toString());
        }
        if (reportName != null) {
            ev.put("report", reportName);
        }
        ev.put("at", now.toString());
        for (NormalizedFinding n : found) {
            if (!fingerprints.add(n.fingerprint())) {
                continue;
            }
            Optional<FindingRow> existing = store.findingByFingerprint(scan.projectId(), n.fingerprint());
            if (existing.isEmpty()) {
                String key = String.format("SF-%04d", store.nextFindingNumber(scan.projectId()));
                FindingRow f = new FindingRow(Ids.newId(), scan.projectId(), key, n.title(), n.description(), n.cwe(),
                        n.severity().name(), "NEW", n.tool(), n.ruleId(), json.writeValueAsString(n.location()), n.fingerprint(),
                        "TOOL", null, scan.id(), scan.id(), json.writeValueAsString(List.of(ev)), null, null, null,
                        scan.requestedBy(), scan.agentSessionId(), now, now, 1);
                store.insertFinding(f);
                record(f, null, "NEW", requester, "Reported by " + scan.tool() + " (" + scan.targetLabel() + ")", ev);
                created.add(key);
                if (n.severity() == Severity.CRITICAL || n.severity() == Severity.HIGH) {
                    raisedKeys.add(key);
                    raisedTitles.add(n.title());
                }
                continue;
            }
            FindingRow f = existing.get();
            store.markSeen(f.id(), scan.id(), withEvidence(f, ev), now);
            seen.add(f.findingKey());
            if ("RETEST".equals(f.status()) && reruns(f, scan)) {
                store.updateStatus(f.id(), "REOPENED", f.assigneeId(), null, null, now);
                record(f, "RETEST", "REOPENED", requester, "The re-run of the originating check still reports it", ev);
                reopened.add(f.findingKey());
            } else if ("CLOSED".equals(f.status())) {
                store.updateStatus(f.id(), "REOPENED", f.assigneeId(), null, null, now);
                record(f, "CLOSED", "REOPENED", null, "Reported again by " + scan.tool() + " (regression)", ev);
                reopened.add(f.findingKey());
            }
        }
        // A clean re-run closes the findings it verifies.
        for (FindingRow f : store.byStatus(scan.projectId(), "RETEST")) {
            if (!fingerprints.contains(f.fingerprint()) && reruns(f, scan) && "TOOL".equals(f.confirmation())) {
                store.updateStatus(f.id(), "CLOSED", f.assigneeId(), f.fixCommit(), f.fixedAt(), now);
                Map<String, Object> closing = new LinkedHashMap<>(ev);
                closing.put("verification", "originating check re-run after the fix no longer reports it");
                record(f, "RETEST", "CLOSED", requester, "Verified: the re-run of the originating check no longer reports it",
                        closing);
                closed.add(f.findingKey());
            }
        }
        if (!raisedKeys.isEmpty()) {
            events.publishEvent(new SecurityFindingsRaised(scan.projectId(), raisedKeys, raisedTitles, scan.requestedBy()));
        }
        return new Recorded(found.size(), created, seen, reopened, closed);
    }

    /** True when {@code scan} re-runs the check that reported {@code f}, after its fix (same tool and target). */
    private boolean reruns(FindingRow f, ScanRow scan) {
        if (f.originScanId() == null || f.fixedAt() == null || !scan.createdAt().isAfter(f.fixedAt())) {
            return false;
        }
        return store.scan(f.originScanId()).map(o -> o.tool().equals(scan.tool()) && o.targetLabel().equals(scan.targetLabel()))
                .orElse(false);
    }

    // AI review findings (FR-SCN-005) -----------------------------------------------------------------

    /** Records an AI or human review finding (SECURITY_REVIEW); it stays AI_REVIEW until confirmed with evidence. */
    @Transactional
    public FindingRow submitReview(Actor a, UUID projectId, String category, String title, String description, String severity,
            @Nullable Integer cwe, @Nullable String file, @Nullable Integer line) {
        access.require(AccessRequest.of(a.userId(), Operation.SECURITY_REVIEW, projectId));
        ReviewCategory cat;
        try {
            cat = ReviewCategory.valueOf(category == null ? "" : category.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_CATEGORY", "The review category must be one of " + List.of(ReviewCategory.values())
                    + ".");
        }
        Severity sev = severity(severity);
        String t = text(title, "a title", 300, true);
        String d = text(description, "a description", 20_000, true);
        if (cwe != null && (cwe < 1 || cwe > 99_999)) {
            throw new Errors.BadRequest("INVALID_CWE", "Give the CWE number, for example 639.");
        }
        Map<String, Object> loc = new LinkedHashMap<>();
        if (file != null && !file.isBlank()) {
            loc.put("file", text(file, "a file path", 500, false));
        }
        if (line != null && line > 0) {
            loc.put("line", line);
        }
        store.lockProject(projectId);
        String fp = "REVIEW|" + cat + "|" + loc.getOrDefault("file", "") + "|" + loc.getOrDefault("line", "") + "|"
                + t.toLowerCase(Locale.ROOT);
        if (store.findingByFingerprint(projectId, fp).isPresent()) {
            throw new Errors.Conflict("FINDING_EXISTS", "This review finding is already recorded.");
        }
        Instant now = clock.instant();
        String key = String.format("SF-%04d", store.nextFindingNumber(projectId));
        FindingRow f = new FindingRow(Ids.newId(), projectId, key, t, d, cwe, sev.name(), "NEW", "AI_REVIEW", "review:" + cat,
                json.writeValueAsString(loc), fp, "AI_REVIEW", cat.name(), null, null, "[]", null, null, null, a.userId(),
                a.sessionId(), now, now, 1);
        store.insertFinding(f);
        record(f, null, "NEW", a, a.agentRole() == null ? "Review finding" : "AI review finding (needs confirmation evidence)",
                Map.of("category", cat.name()));
        audit.record(AuditEvent.byUser(a.userId(), "SECURITY_REVIEW_FINDING", projectId, Map.of("finding", key, "category",
                cat.name(), "severity", sev.name()), AuditEvent.Outcome.SUCCESS));
        return store.finding(f.id()).orElseThrow();
    }

    /**
     * Confirms an AI review finding with evidence (FR-SCN-005): a tool finding of the project, a
     * sandbox run or a failing test execution of the project; a person may instead describe a
     * reproduction. Agents always give verifiable evidence.
     */
    @Transactional
    public FindingRow confirm(Actor a, UUID findingId, @Nullable String toolFindingKey, @Nullable UUID runId,
            @Nullable UUID executionId, @Nullable String reproduction) {
        FindingRow f = store.findingForUpdate(findingId).orElseThrow(() -> new Errors.NotFound("The finding"));
        access.require(AccessRequest.of(a.userId(), Operation.SECURITY_REVIEW, f.projectId()));
        if (!"AI_REVIEW".equals(f.confirmation())) {
            throw new Errors.RuleViolation("NOT_AI_REVIEW", f.findingKey() + " is already " + f.confirmation().toLowerCase(Locale.ROOT)
                    + ".");
        }
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("confirmation", "true");
        if (toolFindingKey != null && !toolFindingKey.isBlank()) {
            FindingRow t = store.findingByKey(f.projectId(), toolFindingKey.strip().toUpperCase(Locale.ROOT))
                    .filter(x -> "TOOL".equals(x.confirmation()))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_FINDING", toolFindingKey + " is not a tool finding of this project."));
            ev.put("toolFinding", t.findingKey());
        } else if (runId != null) {
            SandboxRuns.RunInfo run = runs.run(runId).filter(r -> r.projectId().equals(f.projectId()) && "FINISHED".equals(r.status()))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_RUN", "The run is not a finished run of this project."));
            ev.put("run", run.id().toString());
        } else if (executionId != null) {
            TestQuery.ExecutionInfo e = tests.execution(executionId).filter(x -> x.projectId().equals(f.projectId()))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_EXECUTION", "The execution is not part of this project."));
            if (!"FAIL".equals(e.status()) || "AI-HEURISTIC".equals(e.label())) {
                throw new Errors.BadRequest("NOT_EVIDENCE", "A confirming execution is a failing automated or human-executed test.");
            }
            ev.put("execution", e.id().toString());
        } else if (a.agentRole() == null && reproduction != null && reproduction.strip().length() >= 30) {
            ev.put("reproduction", text(reproduction, "the reproduction", 5000, true));
        } else {
            throw new Errors.BadRequest("EVIDENCE_REQUIRED", "Confirm with a tool finding, a sandbox run or a failing test execution"
                    + (a.agentRole() == null ? ", or describe how you reproduced it (30 characters or more)." : "."));
        }
        ev.put("at", clock.instant().toString());
        store.confirm(f.id(), withEvidence(f, ev), clock.instant());
        record(f, f.status(), f.status(), a, "Confirmed with evidence", ev);
        audit.record(AuditEvent.byUser(a.userId(), "SECURITY_FINDING_CONFIRMED", f.projectId(), Map.of("finding", f.findingKey()),
                AuditEvent.Outcome.SUCCESS));
        Severity sev = Severity.valueOf(f.severity());
        if (sev == Severity.CRITICAL || sev == Severity.HIGH) {
            events.publishEvent(new SecurityFindingsRaised(f.projectId(), List.of(f.findingKey()), List.of(f.title()), a.userId()));
        }
        return store.finding(f.id()).orElseThrow();
    }

    // Transitions ------------------------------------------------------------------------------------

    @Transactional
    public Outcome transition(Actor a, UUID findingId, String to, TransitionInput in) {
        FindingRow f = store.findingForUpdate(findingId).orElseThrow(() -> new Errors.NotFound("The finding"));
        IssueStatus from = IssueStatus.valueOf(f.status());
        IssueStatus target;
        try {
            target = IssueStatus.valueOf(to == null ? "" : to.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_STATUS", "Unknown status " + to + ".");
        }
        Transition t = IssueLifecycle.find(from, target).orElseThrow(() -> new Errors.RuleViolation("TRANSITION_NOT_ALLOWED",
                f.findingKey() + " cannot go from " + from + " to " + target + "; allowed: "
                        + IssueLifecycle.from(from).stream().map(x -> x.to().name()).toList() + "."));
        if (t.group() == Group.SYSTEM) {
            throw new Errors.RuleViolation("SYSTEM_TRANSITION", from + " → " + target + " is taken by the platform when a successful "
                    + "build contains the fix commit.");
        }
        if ("AI_REVIEW".equals(f.confirmation()) && target != IssueStatus.REJECTED) {
            throw new Errors.RuleViolation("NEEDS_CONFIRMATION", f.findingKey() + " is an unconfirmed AI review finding; confirm it "
                    + "with evidence first (FR-SCN-005), or reject it.");
        }
        Set<Group> groups = groups(a, f.projectId());
        if (!groups.contains(t.group())) {
            if (IssueLifecycle.requestable(t, groups) && a.acting() != Acting.DEVELOPER_AGENT) {
                return requestOwner(a, f, target, in.comment());
            }
            if (a.acting() == Acting.DEVELOPER_AGENT) {
                throw new Errors.RuleViolation("ROLE_CANNOT_TRANSITION", "The Developer agent moves findings only to IN_PROGRESS and "
                        + "FIXED (BR-31).");
            }
            requireGroup(a.userId(), t.group(), f.projectId());
            throw new Errors.RuleViolation("ROLE_CANNOT_TRANSITION", "Agents do not take Owner decisions.");
        }
        requireGroup(a.userId(), t.group(), f.projectId());
        return apply(a, f, t, in);
    }

    private Outcome apply(Actor a, FindingRow f, Transition t, TransitionInput in) {
        UUID assignee = f.assigneeId();
        String fixCommit = f.fixCommit();
        Instant fixedAt = f.fixedAt();
        Map<String, Object> ev = new LinkedHashMap<>();
        String comment = in.comment() == null ? "" : in.comment().strip();
        Instant now = clock.instant();
        switch (t.needs()) {
            case ASSIGNEE -> {
                if (in.assigneeId() == null || !may(in.assigneeId(), Operation.DEFECT_FIX, f.projectId())) {
                    throw new Errors.BadRequest("ASSIGNEE_CANNOT_FIX", "Assign a project member holding the DEVELOPER capability.");
                }
                assignee = in.assigneeId();
                ev.put("assignee", assignee.toString());
            }
            case COMMENT, JUSTIFICATION -> {
                if (comment.isEmpty()) {
                    throw new Errors.BadRequest("COMMENT_REQUIRED", t.needs() == Needs.JUSTIFICATION
                            ? "Give the justification for " + t.to() + "." : "Say why.");
                }
            }
            case FIX_COMMIT -> {
                String sha = in.fixCommit() == null ? "" : in.fixCommit().strip().toLowerCase(Locale.ROOT);
                fixCommit = commits.resolve(f.projectId(), sha).orElseThrow(() -> new Errors.BadRequest("UNKNOWN_COMMIT",
                        "Give the fix commit; " + (sha.isEmpty() ? "none was given" : sha + " is not in the project's repository") + "."));
                fixedAt = now;
                ev.put("fixCommit", fixCommit);
            }
            case PASSING_RETEST, FAILING_RETEST -> verify(f, t.needs() == Needs.PASSING_RETEST, in, ev);
            case NOTHING, BUILD_WITH_FIX -> {
                // nothing more to check
            }
        }
        if (t.to() == IssueStatus.REOPENED) {
            fixCommit = null;
            fixedAt = null;
        }
        store.updateStatus(f.id(), t.to().name(), assignee, fixCommit, fixedAt, now);
        record(f, f.status(), t.to().name(), a, comment, ev);
        audit.record(new AuditEvent(a.userId(), a.agentRole() == null ? AuditEvent.ActorType.USER : AuditEvent.ActorType.SYSTEM,
                "SECURITY_FINDING_TRANSITION", f.projectId(), Map.of("finding", f.findingKey(), "from", f.status(), "to",
                        t.to().name()), AuditEvent.Outcome.SUCCESS));
        if (t.to() == IssueStatus.DEFERRED || t.to() == IssueStatus.ACCEPTED_RISK) {
            store.pendingRequest(f.id()).ifPresent(r -> store.decideRequest(r.id(), "WITHDRAWN", a.userId(),
                    "Decided directly by the Owner", now));
        }
        if (t.to() == IssueStatus.FIXED) {
            FindingRow fixed = store.finding(f.id()).orElseThrow();
            for (SandboxRuns.RunInfo run : runs.recentRuns(f.projectId())) {
                if (containsFix(run, f.projectId(), fixCommit)) {
                    retest(fixed, run);
                    return new Outcome("RETEST", false, null);
                }
            }
        }
        return new Outcome(t.to().name(), false, null);
    }

    /**
     * Manual verification evidence (FR-SCN-007): for a tool finding, a later scan of the originating
     * check that does (reopen) or does not (close) report it; for a confirmed review finding, a
     * sandbox run or test execution recorded after the fix.
     */
    private void verify(FindingRow f, boolean passing, TransitionInput in, Map<String, Object> ev) {
        if (f.fixedAt() == null) {
            throw new Errors.RuleViolation("NO_FIX", f.findingKey() + " has no recorded fix.");
        }
        if (in.scanId() != null) {
            ScanRow scan = store.scan(in.scanId()).filter(s -> s.projectId().equals(f.projectId()) && "INGESTED".equals(s.status()))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_SCAN", "The scan is not an ingested scan of this project."));
            if (!reruns(f, scan)) {
                throw new Errors.BadRequest("NOT_ORIGINATING_CHECK", "Verification re-runs the originating check (same tool and "
                        + "target) after the fix (FR-SCN-007).");
            }
            boolean stillReported = f.lastSeenScanId() != null && f.lastSeenScanId().equals(scan.id());
            if (passing == stillReported) {
                throw new Errors.BadRequest("WRONG_RESULT", passing ? "That scan still reports " + f.findingKey() + "."
                        : "That scan no longer reports " + f.findingKey() + ".");
            }
            ev.put("scan", scan.id().toString());
            return;
        }
        if ("TOOL".equals(f.confirmation())) {
            throw new Errors.BadRequest("SCAN_REQUIRED", "A tool finding is verified by re-running its originating check: give "
                    + "the scan.");
        }
        if (in.runId() != null) {
            SandboxRuns.RunInfo run = runs.run(in.runId()).filter(r -> r.projectId().equals(f.projectId()))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_RUN", "The run is not part of this project."));
            if (!run.createdAt().isAfter(f.fixedAt()) || "DEVELOPER".equals(run.purpose())) {
                throw new Errors.BadRequest("NOT_RETEST_EVIDENCE", "Give a non-developer run started after the fix.");
            }
            ev.put("run", run.id().toString());
        } else if (in.executionId() != null) {
            TestQuery.ExecutionInfo e = tests.execution(in.executionId()).filter(x -> x.projectId().equals(f.projectId()))
                    .orElseThrow(() -> new Errors.BadRequest("UNKNOWN_EXECUTION", "The execution is not part of this project."));
            if (!(passing ? "PASS" : "FAIL").equals(e.status()) || "AI-HEURISTIC".equals(e.label())
                    || "DEVELOPER".equals(e.purpose()) || !e.executedAt().isAfter(f.fixedAt())) {
                throw new Errors.BadRequest("NOT_RETEST_EVIDENCE", "Give a " + (passing ? "passing" : "failing") + " Tester or "
                        + "Security Tester execution recorded after the fix.");
            }
            ev.put("execution", e.id().toString());
        } else {
            throw new Errors.BadRequest("EVIDENCE_REQUIRED", "Give the scan, run or execution that verifies the fix.");
        }
        if (in.comment() == null || in.comment().isBlank()) {
            throw new Errors.BadRequest("COMMENT_REQUIRED", "Say what the evidence shows.");
        }
    }

    private Outcome requestOwner(Actor a, FindingRow f, IssueStatus target, @Nullable String justification) {
        String j = text(justification, "a justification", 5000, true);
        if (store.pendingRequest(f.id()).isPresent()) {
            throw new Errors.Conflict("REQUEST_PENDING", f.findingKey() + " already has a request waiting for the Owner.");
        }
        UUID id = Ids.newId();
        store.insertRequest(new RequestRow(id, f.id(), f.projectId(), target.name(), j, a.userId(), a.sessionId(), "PENDING", null,
                null, clock.instant(), null));
        audit.record(AuditEvent.byUser(a.userId(), "SECURITY_FINDING_OWNER_REQUESTED", f.projectId(), Map.of("finding",
                f.findingKey(), "to", target.name()), AuditEvent.Outcome.SUCCESS));
        return new Outcome(f.status(), true, id);
    }

    @Transactional
    public Outcome decideRequest(UUID actorId, UUID findingId, boolean approve, @Nullable String comment) {
        FindingRow f = store.findingForUpdate(findingId).orElseThrow(() -> new Errors.NotFound("The finding"));
        access.require(AccessRequest.of(actorId, Operation.DEFECT_OWNER_DECIDE, f.projectId()));
        RequestRow r = store.pendingRequest(findingId).orElseThrow(() -> new Errors.Conflict("NO_REQUEST",
                f.findingKey() + " has no request waiting for the Owner."));
        Instant now = clock.instant();
        if (!approve) {
            store.decideRequest(r.id(), "REJECTED", actorId, text(comment, "a reason", 5000, true), now);
            return new Outcome(f.status(), false, r.id());
        }
        Transition t = IssueLifecycle.find(IssueStatus.valueOf(f.status()), IssueStatus.valueOf(r.targetStatus()))
                .orElseThrow(() -> new Errors.Conflict("STALE_REQUEST", f.findingKey() + " is no longer NEW; the request lapses."));
        store.decideRequest(r.id(), "APPROVED", actorId, comment, now);
        return apply(Actor.human(actorId), f, t, new TransitionInput("Approved by the Owner: " + r.justification()
                + (comment == null || comment.isBlank() ? "" : " — " + comment), null, null, null, null, null));
    }

    /** Raises a defect for a confirmed finding (FR-SCN-006). */
    @Transactional
    public String raiseDefect(Actor a, UUID findingId) {
        FindingRow f = store.finding(findingId).orElseThrow(() -> new Errors.NotFound("The finding"));
        if ("AI_REVIEW".equals(f.confirmation())) {
            throw new Errors.RuleViolation("NEEDS_CONFIRMATION", f.findingKey() + " needs confirmation evidence before a defect is "
                    + "raised for it.");
        }
        String location = json.readTree(f.locationJson()).toString();
        return defects.raiseForFinding(a.userId(), a.agentRole(), f.projectId(), f.findingKey(), f.findingKey() + ": " + f.title(),
                f.severity(), f.description() + "\n\nTool: " + f.tool() + " · rule " + f.ruleId()
                        + (f.cwe() == null ? "" : " · CWE-" + f.cwe()) + "\nLocation: " + location,
                "Re-run the originating check (" + f.tool() + ") against the same target.", a.sessionId(), a.jobId());
    }

    // FIXED → RETEST when a successful build contains the fix (SDD 11.2) ------------------------------

    private boolean containsFix(SandboxRuns.RunInfo run, UUID projectId, @Nullable String fixCommit) {
        if (fixCommit == null || !"BUILD".equals(run.kind()) || !"FINISHED".equals(run.status()) || !"EXITED".equals(run.outcome())
                || run.exitCode() == null || run.exitCode() != 0 || run.commitSha() == null) {
            return false;
        }
        return commits.contains(projectId, run.commitSha().replace("+changes", ""), fixCommit);
    }

    private void retest(FindingRow f, SandboxRuns.RunInfo run) {
        store.updateStatus(f.id(), "RETEST", f.assigneeId(), f.fixCommit(), f.fixedAt(), clock.instant());
        record(f, "FIXED", "RETEST", null, "Build run " + run.id() + " succeeded on " + run.commitSha() + ", which contains the fix "
                + "commit; re-run the originating check to verify", Map.of("run", run.id().toString(), "commit", run.commitSha(),
                        "fixCommit", f.fixCommit() == null ? "" : f.fixCommit()));
    }

    @Override
    @Transactional
    public @Nullable String runFinished(UUID runId) {
        SandboxRuns.RunInfo run = runs.run(runId).orElse(null);
        if (run == null || !"BUILD".equals(run.kind())) {
            return null;
        }
        List<String> moved = new ArrayList<>();
        for (FindingRow f : store.byStatus(run.projectId(), "FIXED")) {
            if (containsFix(run, run.projectId(), f.fixCommit())) {
                retest(store.findingForUpdate(f.id()).orElseThrow(), run);
                moved.add(f.findingKey());
            }
        }
        return moved.isEmpty() ? null : "findings ready for verification: " + String.join(", ", moved);
    }

    // Queries ----------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<FindingRow> list(UUID projectId, Filter filter) {
        return store.findings(projectId, filter);
    }

    @Transactional(readOnly = true)
    public FindingRow finding(UUID id) {
        return store.finding(id).orElseThrow(() -> new Errors.NotFound("The finding"));
    }

    @Transactional(readOnly = true)
    public FindingRow byKey(UUID projectId, String key) {
        return store.findingByKey(projectId, key == null ? "" : key.strip().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new Errors.NotFound("Finding " + key));
    }

    @Transactional(readOnly = true)
    public List<IssueHistory.Entry> history(UUID findingId) {
        return history.findingHistory(findingId);
    }

    @Transactional(readOnly = true)
    public List<RequestRow> requests(UUID findingId) {
        return store.requests(findingId);
    }

    /** Transitions the user could take or request now (FR-PRM-006). */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> available(UUID userId, FindingRow f) {
        Set<Group> groups = groups(Actor.human(userId), f.projectId());
        boolean pending = store.pendingRequest(f.id()).isPresent();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Transition t : IssueLifecycle.from(IssueStatus.valueOf(f.status()))) {
            if ("AI_REVIEW".equals(f.confirmation()) && t.to() != IssueStatus.REJECTED) {
                continue;
            }
            if (groups.contains(t.group())) {
                out.add(Map.of("to", t.to().name(), "needs", t.needs().name(), "request", false));
            } else if (IssueLifecycle.requestable(t, groups) && !pending) {
                out.add(Map.of("to", t.to().name(), "needs", t.needs().name(), "request", true));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<OpenFinding> openFindings(UUID projectId) {
        List<String> open = EnumSet.copyOf(IssueStatus.OPEN).stream().map(Enum::name).toList();
        return store.findings(projectId, new Filter(open, null, null, null, null)).stream()
                .map(f -> new OpenFinding(f.findingKey(), f.title(), f.severity(), f.status(), f.tool(),
                        !"AI_REVIEW".equals(f.confirmation()))).toList();
    }

    @Override
    public String linkType() {
        return "FINDING";
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> resolve(UUID projectId, String target) {
        return store.findingByKey(projectId, target).map(f -> f.title() + " (" + f.severity() + ", " + f.tool() + ")");
    }

    static Severity severity(@Nullable String s) {
        try {
            return Severity.valueOf(s == null ? "" : s.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_SEVERITY", "The severity must be one of " + List.of(Severity.values()) + ".");
        }
    }

    static String text(@Nullable String s, String field, int max, boolean required) {
        String v = s == null ? "" : s.strip();
        if ((required && v.isEmpty()) || v.length() > max) {
            throw new Errors.BadRequest("INVALID_INPUT", "Give " + field + " of " + (required ? "1" : "0") + " to " + max
                    + " characters.");
        }
        return v;
    }
}
