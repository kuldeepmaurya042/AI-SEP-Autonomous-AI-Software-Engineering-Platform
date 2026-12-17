package com.aisep.release.application;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.approval.api.ApprovalDecided;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.approval.api.Decision;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.documents.api.DocumentQuery;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobView;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.project.api.ProjectSummary;
import com.aisep.release.domain.ReleaseEvaluator;
import com.aisep.release.domain.ReleaseEvaluator.Criterion;
import com.aisep.release.domain.ReleaseEvaluator.Evaluation;
import com.aisep.release.domain.ReleaseInputs;
import com.aisep.release.infrastructure.JdbcReleaseStore;
import com.aisep.release.infrastructure.JdbcReleaseStore.DeviationRow;
import com.aisep.release.infrastructure.JdbcReleaseStore.ReleaseRow;
import com.aisep.release.infrastructure.JdbcReleaseStore.VerificationRow;
import com.aisep.scm.api.SourceStatus;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.testing.api.TestEnvironments;

import tools.jackson.databind.json.JsonMapper;

/**
 * Release management (SDD 11.4). Evaluates the criteria on demand, on a schedule and after runs and
 * decisions; records stage statuses; prepares a release candidate when everything but REL-14 is met
 * at a finished execution; sets READY_FOR_RELEASE only from the evaluation (BR-40) and leaves it when a
 * criterion stops being met; requests the final release approval and records RELEASED when the Owner
 * gives it (FR-RLS-004). No API sets a project state.
 */
@Service
public class ReleaseService {

    private static final Logger log = LoggerFactory.getLogger(ReleaseService.class);
    public static final String ARTIFACT_TYPE = "release";
    static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{N} ._+-]{1,60}");
    static final Pattern URL = Pattern.compile("^https?://([a-z0-9][a-z0-9.-]{0,62})(?::([0-9]{1,5}))?(/.*)?$");

    private final ReleaseInputsCollector collector;
    private final JdbcReleaseStore store;
    private final ProjectDirectory projects;
    private final ProjectLifecycle lifecycle;
    private final Approvals approvals;
    private final JobScheduler jobs;
    private final SandboxRuns runs;
    private final SourceStatus source;
    private final DocumentQuery documents;
    private final TestEnvironments environments;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    ReleaseService(ReleaseInputsCollector collector, JdbcReleaseStore store, ProjectDirectory projects, ProjectLifecycle lifecycle,
            Approvals approvals, JobScheduler jobs, SandboxRuns runs, SourceStatus source, DocumentQuery documents,
            TestEnvironments environments, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.collector = collector;
        this.store = store;
        this.projects = projects;
        this.lifecycle = lifecycle;
        this.approvals = approvals;
        this.jobs = jobs;
        this.runs = runs;
        this.source = source;
        this.documents = documents;
        this.environments = environments;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    private ProjectSummary project(UUID projectId) {
        return projects.find(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
    }

    // --- evaluation ------------------------------------------------------------------------------

    /**
     * Evaluates every criterion, stores the results and stage statuses, and applies what follows from
     * them: a candidate is prepared, READY_FOR_RELEASE entered or left (FR-RLS-001..003).
     */
    @Transactional
    public Evaluation evaluate(UUID projectId) {
        store.lockProject(projectId);
        ProjectSummary p = project(projectId);
        ReleaseInputs in = collector.collect(projectId);
        Evaluation e = ReleaseEvaluator.evaluate(in);
        java.time.Instant now = clock.instant();
        Map<String, Boolean> before = new HashMap<>();
        store.criteria(projectId).forEach(c -> before.put(c.criterion(), c.met()));
        List<String> changed = new ArrayList<>();
        for (ReleaseEvaluator.Result r : e.results()) {
            store.saveCriterion(projectId, r.criterion().id(), r.met(), r.detail(), json.writeValueAsString(r.evidence()),
                    e.commitSha(), now);
            Boolean was = before.get(r.criterion().id());
            if (was == null || was != r.met()) {
                changed.add(r.criterion().id() + (r.met() ? " met" : " not met"));
            }
        }
        if (!changed.isEmpty()) {
            audit.record(AuditEvent.bySystem("RELEASE_CRITERIA_EVALUATED", projectId, Map.of("changed", String.join(", ", changed),
                    "commit", e.commitSha() == null ? "none" : e.commitSha()), AuditEvent.Outcome.SUCCESS));
        }
        for (ReleaseEvaluator.Stage s : e.stages()) {
            boolean was = store.stage(projectId, s.status().name()).map(JdbcReleaseStore.StageRow::met).orElse(false);
            store.saveStage(projectId, s.status().name(), s.met(), json.writeValueAsString(s.reasons()), now);
            if (was != s.met()) {
                audit.record(AuditEvent.bySystem(s.met() ? "STAGE_STATUS_REACHED" : "STAGE_STATUS_LOST", projectId,
                        Map.of("status", s.status().name()), AuditEvent.Outcome.SUCCESS));
            }
        }
        apply(p, in, e);
        return e;
    }

    private void apply(ProjectSummary p, ReleaseInputs in, Evaluation e) {
        UUID projectId = p.id();
        Optional<ReleaseRow> open = store.open(projectId);
        if (p.state() == ProjectState.READY_FOR_RELEASE && !e.ready()) {
            String unmet = unmet(e);
            open.ifPresent(r -> store.supersede(r.id(), "Criteria no longer met: " + unmet, clock.instant()));
            lifecycle.transition(projectId, ProjectState.READY_FOR_RELEASE, ProjectState.IN_PROGRESS, null,
                    "Release criteria no longer met: " + unmet);
            audit.record(AuditEvent.bySystem("RELEASE_READINESS_LOST", projectId, Map.of("unmet", unmet),
                    AuditEvent.Outcome.SUCCESS));
            return;
        }
        if (p.state() != ProjectState.IN_PROGRESS) {
            return;
        }
        // A candidate at an older commit, or one whose criteria fell back, is not the release any more.
        if (open.isPresent() && (!open.get().commitSha().equals(e.commitSha()) || !e.preparable() && !e.ready())) {
            store.supersede(open.get().id(), open.get().commitSha().equals(e.commitSha()) ? "Criteria no longer met: " + unmet(e)
                    : "A newer commit exists", clock.instant());
            open = Optional.empty();
        }
        if (e.ready() && open.isPresent() && "CANDIDATE".equals(open.get().status())) {
            ReleaseRow r = open.get();
            lifecycle.transition(projectId, ProjectState.IN_PROGRESS, ProjectState.READY_FOR_RELEASE, null,
                    "All release criteria REL-01..REL-15 are met at " + r.commitSha());
            ApprovalView a = approvals.request(projectId, Checkpoint.FINAL_RELEASE, ARTIFACT_TYPE, r.id().toString(),
                    r.manifestSha256() == null ? "" : r.manifestSha256(), r.releaseKey() + " (" + r.versionLabel() + ") at commit "
                            + r.commitSha().substring(0, 12), null);
            store.setApproval(r.id(), a.id());
            audit.record(AuditEvent.bySystem("READY_FOR_RELEASE", projectId, Map.of("release", r.releaseKey(), "commit",
                    r.commitSha(), "approvalId", a.id().toString()), AuditEvent.Outcome.SUCCESS));
            return;
        }
        if (e.preparable() && open.isEmpty() && in.head() != null
                && store.releases(projectId).stream().noneMatch(r -> in.head().equals(r.commitSha()))) {
            startPreparation(projectId, in.head(), null, null);
        }
    }

    private static String unmet(Evaluation e) {
        List<String> out = new ArrayList<>();
        for (ReleaseEvaluator.Result r : e.results()) {
            if (!r.met()) {
                out.add(r.criterion().id());
            }
        }
        return out.isEmpty() ? "none" : String.join(", ", out);
    }

    private ReleaseRow startPreparation(UUID projectId, String commit, @Nullable String label, @Nullable UUID actor) {
        ProjectSummary p = project(projectId);
        int no = store.nextReleaseNo(projectId);
        ReleaseRow r = new ReleaseRow(Ids.newId(), projectId, no, p.key() + "-R" + no, label == null ? "Release " + no : label,
                commit, "PREPARING", null, null, null, null, null, "", null, null, actor, clock.instant(), null, null);
        store.insertRelease(r);
        JobView job = jobs.submit(JobRequest.of(ReleasePackager.JOB_TYPE, ConcurrencyClass.SYSTEM,
                json.writeValueAsString(Map.of("releaseId", r.id().toString()))).forProject(projectId).requestedBy(actor)
                .withIdempotencyKey("release:" + r.id()).withMaxAttempts(3));
        store.setJob(r.id(), job.id());
        audit.record(actor == null
                ? AuditEvent.bySystem("RELEASE_PREPARATION_STARTED", projectId, Map.of("release", r.releaseKey(), "commit", commit),
                        AuditEvent.Outcome.SUCCESS)
                : AuditEvent.byUser(actor, "RELEASE_PREPARATION_STARTED", projectId, Map.of("release", r.releaseKey(), "commit",
                        commit), AuditEvent.Outcome.SUCCESS));
        return store.release(r.id()).orElseThrow();
    }

    /** Re-evaluates the projects whose release status can change. */
    @Scheduled(fixedDelayString = "${aisep.release.evaluation-interval:PT2M}", initialDelayString = "PT1M")
    void scheduled() {
        for (UUID projectId : projects.inStates(Set.of(ProjectState.IN_PROGRESS, ProjectState.READY_FOR_RELEASE))) {
            try {
                evaluate(projectId);
            } catch (RuntimeException ex) {
                log.warn("Release evaluation failed for project {}: {}", projectId, ex.toString());
            }
        }
    }

    /** Records RELEASED when the Owner approves the candidate; any other decision sends the project back to work. */
    @ApplicationModuleListener
    void on(ApprovalDecided event) {
        if (!ARTIFACT_TYPE.equals(event.artifactType())) {
            return;
        }
        decided(event);
    }

    void decided(ApprovalDecided event) {
        UUID releaseId = UUID.fromString(event.artifactId());
        store.lockProject(event.projectId());
        ReleaseRow r = store.release(releaseId).orElse(null);
        ProjectSummary p = project(event.projectId());
        if (r == null || !"CANDIDATE".equals(r.status()) || p.state() != ProjectState.READY_FOR_RELEASE) {
            return;
        }
        if (event.decision() == Decision.APPROVED) {
            store.released(r.id(), event.approvalId(), clock.instant());
            lifecycle.transition(p.id(), ProjectState.READY_FOR_RELEASE, ProjectState.RELEASED, null,
                    r.releaseKey() + " released with the final release approval");
            audit.record(AuditEvent.bySystem("RELEASED", p.id(), Map.of("release", r.releaseKey(), "commit", r.commitSha(),
                    "manifestSha256", r.manifestSha256() == null ? "" : r.manifestSha256(), "approvalId",
                    event.approvalId().toString()), AuditEvent.Outcome.SUCCESS));
        } else {
            String note = "Final release approval: " + event.decision() + (event.comment() == null || event.comment().isBlank()
                    ? "" : " — " + event.comment());
            store.supersede(r.id(), note, clock.instant());
            lifecycle.transition(p.id(), ProjectState.READY_FOR_RELEASE, ProjectState.IN_PROGRESS, null, note);
            audit.record(AuditEvent.bySystem("RELEASE_NOT_APPROVED", p.id(), Map.of("release", r.releaseKey(), "decision",
                    event.decision().name()), AuditEvent.Outcome.SUCCESS));
        }
    }

    // --- actions ---------------------------------------------------------------------------------

    /**
     * Prepares a release candidate on request (FR-RLS-004/-005): allowed when everything but REL-14
     * is met at a finished execution and no release is in preparation or awaiting approval.
     */
    @Transactional
    public ReleaseRow prepare(UUID actorId, UUID projectId, @Nullable String label) {
        String l = label == null || label.isBlank() ? null : label.strip();
        if (l != null && !LABEL.matcher(l).matches()) {
            throw new Errors.BadRequest("INVALID_LABEL", "A version label has 1 to 60 letters, digits, spaces and . _ + -.");
        }
        Evaluation e = evaluate(projectId);
        ProjectSummary p = project(projectId);
        if (p.state() == ProjectState.DELIVERED_LIMITED_SCOPE) {
            throw new Errors.RuleViolation("LIMITED_SCOPE", "A limited-scope project is not released (BR-42): "
                    + e.result(Criterion.REL_15).detail());
        }
        Optional<ReleaseRow> open = store.open(projectId);
        if (open.isPresent()) {
            throw new Errors.Conflict("RELEASE_OPEN", open.get().releaseKey() + " is " + open.get().status().toLowerCase(
                    java.util.Locale.ROOT) + ".");
        }
        if (!e.preparable() || p.state() != ProjectState.IN_PROGRESS) {
            throw new Errors.RuleViolation("CRITERIA_NOT_MET", "A release is prepared when REL-01..REL-13 and REL-15 are met "
                    + "at a finished execution. Not met: " + unmet(e).replace("REL-14, ", "").replace(", REL-14", ""));
        }
        ReleaseRow r = startPreparation(projectId, e.commitSha(), l, actorId);
        return r;
    }

    /**
     * Runs the generated installation instructions in the sandbox at the head commit (REL-13): the
     * build and test commands the current Installation & Deployment Guide lists, on a fresh copy of the
     * source, with the project's test environment beside it when its suites declare one; the
     * environment must answer on its port.
     */
    @Transactional
    public VerificationRow verifyDeployment(UUID actorId, UUID projectId) {
        String head = source.headSha(projectId).orElseThrow(() -> new Errors.RuleViolation("NO_REPOSITORY",
                "The project has no repository commit."));
        DocumentQuery.CurrentVersion guide = documents.current(projectId).stream().filter(d -> "INSTALL_GUIDE".equals(d.type()))
                .findFirst().orElseThrow(() -> new Errors.RuleViolation("NO_GUIDE",
                        "Generate the Installation & Deployment Guide first."));
        if (!Set.of("COMPLETE", "PENDING_APPROVAL", "APPROVED").contains(guide.status()) || !head.equals(guide.commitSha())) {
            throw new Errors.RuleViolation("GUIDE_NOT_CURRENT", guide.documentNumber() + " v" + guide.versionNo() + " is "
                    + guide.status() + " at " + (guide.commitSha() == null ? "no commit" : guide.commitSha().substring(0, 12))
                    + "; it must be complete at the release commit " + head.substring(0, 12) + ".");
        }
        ProjectDirectory.Commands commands = projects.commands(projectId).orElse(new ProjectDirectory.Commands(List.of(), List.of()));
        if (commands.build().isEmpty() && commands.test().isEmpty()) {
            throw new Errors.RuleViolation("NO_COMMANDS", "The guide lists no build or test commands.");
        }
        List<String> script = new ArrayList<>();
        script.add("rm -rf /workspace/work/app && cp -R /workspace/src /workspace/work/app && chmod -R u+w /workspace/work/app");
        script.add("cd /workspace/work/app");
        script.addAll(commands.build());
        script.addAll(commands.test());
        String environment = environments.environmentAssets(projectId).stream().findFirst().orElse(null);
        if (environment != null) {
            TestEnvironments.Resolved resolved = environments.resolve(projectId, environment);
            String probe = probe(resolved.baseUrl());
            if (probe != null) {
                script.add(probe);
            }
        }
        SandboxRuns.Started started = runs.startDeploymentRun(actorId, projectId, script, null);
        VerificationRow v = new VerificationRow(Ids.newId(), projectId, started.runId(), head, guide.versionId(), environment,
                json.writeValueAsString(script), actorId, clock.instant());
        store.insertVerification(v);
        audit.record(AuditEvent.byUser(actorId, "DEPLOYMENT_VERIFICATION_STARTED", projectId, Map.of("runId",
                started.runId().toString(), "commit", head, "guide", guide.documentNumber() + " v" + guide.versionNo()),
                AuditEvent.Outcome.SUCCESS));
        return v;
    }

    /** A bash check that the test environment answers on its port, retried for one minute. */
    static @Nullable String probe(@Nullable String baseUrl) {
        if (baseUrl == null) {
            return null;
        }
        Matcher m = URL.matcher(baseUrl);
        if (!m.matches()) {
            return null;
        }
        String host = m.group(1);
        int port = m.group(2) != null ? Integer.parseInt(m.group(2)) : baseUrl.startsWith("https") ? 443 : 80;
        if (port < 1 || port > 65535) {
            return null;
        }
        return "for i in $(seq 1 30); do (exec 3<>/dev/tcp/" + host + "/" + port + ") 2>/dev/null && echo 'Environment answers on "
                + host + ":" + port + "' && break; [ \"$i\" = 30 ] && echo 'Environment did not answer on " + host + ":" + port
                + "' && exit 1; sleep 2; done";
    }

    /** Records a requirement released without full traceability, with the reason (REL-12). */
    @Transactional
    public DeviationRow recordDeviation(UUID actorId, UUID projectId, String requirementKey, String reason) {
        String key = requirementKey == null ? "" : requirementKey.strip();
        String why = reason == null ? "" : reason.strip();
        if (why.length() < 10 || why.length() > 2000) {
            throw new Errors.BadRequest("INVALID_REASON", "Give a reason of 10 to 2000 characters.");
        }
        ReleaseInputs in = collector.collect(projectId);
        if (in.trace().stream().noneMatch(t -> t.requirement().equals(key))) {
            throw new Errors.BadRequest("UNKNOWN_REQUIREMENT", key + " is not a requirement of the approved baseline.");
        }
        DeviationRow d = new DeviationRow(Ids.newId(), projectId, key, why, actorId, clock.instant(), null, null);
        if (!store.insertDeviation(d)) {
            throw new Errors.Conflict("DEVIATION_EXISTS", "A deviation is already recorded for " + key + ".");
        }
        audit.record(AuditEvent.byUser(actorId, "RELEASE_DEVIATION_RECORDED", projectId, Map.of("requirement", key),
                AuditEvent.Outcome.SUCCESS));
        return store.deviation(d.id()).orElseThrow();
    }

    @Transactional
    public void withdrawDeviation(UUID actorId, UUID deviationId) {
        DeviationRow d = store.deviation(deviationId).orElseThrow(() -> new Errors.NotFound("The deviation"));
        if (store.withdrawDeviation(deviationId, actorId, clock.instant()) == 0) {
            throw new Errors.Conflict("ALREADY_WITHDRAWN", "The deviation was already withdrawn.");
        }
        audit.record(AuditEvent.byUser(actorId, "RELEASE_DEVIATION_WITHDRAWN", d.projectId(), Map.of("requirement",
                d.requirementKey()), AuditEvent.Outcome.SUCCESS));
    }

    // --- reads -------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<DeviationRow> deviations(UUID projectId) {
        return store.deviations(projectId);
    }

    @Transactional(readOnly = true)
    public List<VerificationRow> verifications(UUID projectId) {
        return store.verifications(projectId);
    }

    @Transactional(readOnly = true)
    public List<ReleaseRow> releases(UUID projectId) {
        return store.releases(projectId);
    }

    @Transactional(readOnly = true)
    public ReleaseRow release(UUID releaseId) {
        return store.release(releaseId).orElseThrow(() -> new Errors.NotFound("The release"));
    }

    /** Release package downloads are audited (FR-AUD-001): who, which release, which package hash. */
    @Transactional
    public void packageDownloaded(UUID actorId, ReleaseRow release) {
        audit.record(AuditEvent.byUser(actorId, "RELEASE_PACKAGE_DOWNLOADED", release.projectId(), Map.of("release",
                release.releaseKey(), "sha256", String.valueOf(release.packageSha256())), AuditEvent.Outcome.SUCCESS));
    }

    @Transactional(readOnly = true)
    public List<JdbcReleaseStore.ArtifactRow> artifacts(UUID releaseId) {
        return store.artifacts(releaseId);
    }

    @Transactional(readOnly = true)
    public List<JdbcReleaseStore.StageRow> stageStatuses(UUID projectId) {
        return store.stages(projectId);
    }
}
