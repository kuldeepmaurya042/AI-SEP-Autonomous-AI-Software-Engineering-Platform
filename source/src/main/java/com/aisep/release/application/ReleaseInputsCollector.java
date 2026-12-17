package com.aisep.release.application;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.defects.api.DefectQuery;
import com.aisep.documents.api.DocumentQuery;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.orchestration.api.ExecutionStatus;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.project.api.Stage;
import com.aisep.release.domain.ReleaseInputs;
import com.aisep.release.infrastructure.JdbcReleaseStore;
import com.aisep.requirements.api.ArchitectureQuery;
import com.aisep.requirements.api.BaselineQuery;
import com.aisep.scm.api.SourceStatus;
import com.aisep.securitytesting.api.SecurityAssessment;
import com.aisep.testing.api.TestQuery;
import com.aisep.traceability.api.TraceQuery;

/** Reads, at one moment, every record the release criteria are evaluated on (SDD 11.4). */
@Component
class ReleaseInputsCollector {

    static final String STAGE_RESULT = "stage-result";

    private final ProjectDirectory projects;
    private final SourceStatus source;
    private final BaselineQuery baselines;
    private final ArchitectureQuery architecture;
    private final Approvals approvals;
    private final ExecutionStatus execution;
    private final SandboxRuns runs;
    private final TestQuery tests;
    private final SecurityAssessment security;
    private final DefectQuery defects;
    private final DocumentQuery documents;
    private final TraceQuery trace;
    private final JdbcReleaseStore store;

    ReleaseInputsCollector(ProjectDirectory projects, SourceStatus source, BaselineQuery baselines, ArchitectureQuery architecture,
            Approvals approvals, ExecutionStatus execution, SandboxRuns runs, TestQuery tests, SecurityAssessment security,
            DefectQuery defects, DocumentQuery documents, TraceQuery trace, JdbcReleaseStore store) {
        this.projects = projects;
        this.source = source;
        this.baselines = baselines;
        this.architecture = architecture;
        this.approvals = approvals;
        this.execution = execution;
        this.runs = runs;
        this.tests = tests;
        this.security = security;
        this.defects = defects;
        this.documents = documents;
        this.trace = trace;
        this.store = store;
    }

    static ReleaseInputs.Run run(SandboxRuns.RunInfo r) {
        return new ReleaseInputs.Run(r.id(), r.kind(), r.status(), r.outcome(), r.exitCode(), r.commitSha(), r.createdAt());
    }

    ReleaseInputs collect(UUID projectId) {
        ProjectSummary p = projects.find(projectId).orElseThrow();
        String head = source.headSha(projectId).orElse(null);
        ReleaseInputs.Baseline baseline = baselines.approved(projectId).map(b -> new ReleaseInputs.Baseline(b.id(), b.baselineNo(),
                b.contentHash(), b.requirements().stream().map(q -> new ReleaseInputs.Requirement(q.key(), q.type(), q.priority()))
                        .toList())).orElse(null);
        String packageHash = architecture.packageHash(projectId);
        ReleaseInputs.Architecture arch = new ReleaseInputs.Architecture(architecture.artifactCount(projectId), packageHash,
                approvals.required(projectId, Checkpoint.ARCHITECTURE), approvals.isApproved(projectId, Checkpoint.ARCHITECTURE,
                        ArchitectureQuery.PACKAGE_ARTIFACT, projectId.toString(), packageHash),
                architecture.openChangeRequests(projectId));
        ExecutionStatus.Status ex = execution.status(projectId);
        ReleaseInputs.Execution exec = new ReleaseInputs.Execution(ex.state(), ex.stages(), ex.tasks().stream()
                .map(t -> new ReleaseInputs.Task(t.key(), t.title(), t.stage(), t.kind(), t.status())).toList());
        List<SandboxRuns.RunInfo> recent = runs.recentRuns(projectId);
        List<ReleaseInputs.Run> builds = recent.stream().filter(r -> "BUILD".equals(r.kind())).map(ReleaseInputsCollector::run)
                .toList();
        List<ReleaseInputs.Case> cases = tests.caseResults(projectId).stream().map(c -> new ReleaseInputs.Case(c.key(), c.title(),
                c.nonFunctional(), c.executionMode(), c.requirementKeys(), c.latestStatus(), c.latestLabel(), c.latestCommit(),
                c.latestExecutionId(), c.nfrResult())).toList();
        SecurityAssessment.Status s = security.status(projectId);
        ReleaseInputs.Security sec = new ReleaseInputs.Security(s.scopeConfirmed(), s.scopeVersion(), s.tools().stream()
                .map(t -> new ReleaseInputs.Tool(t.tool(), t.ran(), t.reason(), t.scanId())).toList(), s.blockingFindings());
        List<ReleaseInputs.Issue> openDefects = defects.openDefects(projectId).stream()
                .map(d -> new ReleaseInputs.Issue(d.key(), d.title(), d.severity(), d.status())).toList();
        List<ReleaseInputs.Document> docs = documents.current(projectId).stream().map(d -> new ReleaseInputs.Document(d.type(),
                d.documentNumber(), d.documentId(), d.versionId(), d.versionNo(), d.status(), d.commitSha(), d.missingEvidence()))
                .toList();
        List<ReleaseInputs.Trace> traces = trace.matrix(projectId).rows().stream()
                .map(r -> new ReleaseInputs.Trace(r.requirement(), r.testCases())).toList();
        Set<String> deviations = store.deviations(projectId).stream().filter(d -> d.withdrawnAt() == null)
                .map(JdbcReleaseStore.DeviationRow::requirementKey).collect(Collectors.toSet());
        ReleaseInputs.Verification verification = null;
        if (head != null) {
            for (JdbcReleaseStore.VerificationRow v : store.verifications(projectId)) {
                if (head.equals(v.commitSha())) {
                    Optional<SandboxRuns.RunInfo> r = runs.run(v.runId());
                    if (r.isPresent()) {
                        verification = new ReleaseInputs.Verification(v.runId(), v.commitSha(), v.guideVersionId(), run(r.get()));
                    }
                    break;
                }
            }
        }
        ReleaseInputs.Candidate candidate = candidate(projectId, head);
        String testingHash = execution.stageHash(projectId, Stage.TESTING);
        return new ReleaseInputs(p.state().name(), p.targetScope().stream().map(Enum::name).collect(Collectors.toSet()), head,
                baseline, arch, exec, builds, cases, sec, openDefects, docs, traces, deviations, verification, candidate,
                approvals.required(projectId, Checkpoint.TESTING_COMPLETION), approvals.isApproved(projectId,
                        Checkpoint.TESTING_COMPLETION, STAGE_RESULT, projectId + ":TESTING", testingHash));
    }

    /** The open release, or the latest release at the head commit. */
    ReleaseInputs.@Nullable Candidate candidate(UUID projectId, @Nullable String head) {
        Optional<JdbcReleaseStore.ReleaseRow> open = store.open(projectId);
        JdbcReleaseStore.ReleaseRow r = open.orElseGet(() -> store.releases(projectId).stream()
                .filter(x -> head != null && head.equals(x.commitSha()) && "RELEASED".equals(x.status())).findFirst().orElse(null));
        return r == null ? null : new ReleaseInputs.Candidate(r.id(), r.releaseKey(), r.status(), r.commitSha(), r.manifestSha256(),
                r.packageSha256());
    }
}
