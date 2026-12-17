package com.aisep.execution.application;

import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.RunResult;
import com.aisep.execution.api.RunSpec.NetworkPolicy;
import com.aisep.execution.api.RunSpec.SourceAccess;
import com.aisep.execution.infrastructure.EgressSettings;
import com.aisep.execution.infrastructure.JdbcExecutionStore;
import com.aisep.execution.infrastructure.JdbcExecutionStore.EvidenceRow;
import com.aisep.execution.infrastructure.JdbcExecutionStore.ImageRow;
import com.aisep.execution.infrastructure.JdbcExecutionStore.RunRow;
import com.aisep.execution.infrastructure.SafeTarExtractor;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobView;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Manual build and test runs (FR-EXE-014): the project's configured commands in a sandbox, as a job
 * that re-checks the requester's rights, with output and reports stored as hashed evidence
 * (FR-EXE-011). Available whether or not cloud AI is enabled.
 */
@Service
public class RunService {

    public enum Kind { BUILD, TEST, SCAN, RENDER, DEPLOY }

    public record Started(UUID runId, UUID jobId) {}

    private final JdbcExecutionStore store;
    private final ProjectDirectory projects;
    private final Capabilities capabilities;
    private final JobScheduler jobs;
    private final EgressSettings egress;
    private final ArtifactStore artifacts;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    RunService(JdbcExecutionStore store, ProjectDirectory projects, Capabilities capabilities, JobScheduler jobs,
            EgressSettings egress, ArtifactStore artifacts, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.projects = projects;
        this.capabilities = capabilities;
        this.jobs = jobs;
        this.egress = egress;
        this.artifacts = artifacts;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public Started start(UUID actorId, UUID projectId, Kind kind, @Nullable String imageName, @Nullable String idempotencyKey) {
        return start(actorId, projectId, kind, imageName, idempotencyKey, "MANUAL", null, null);
    }

    /**
     * Starts a run for an agent session: {@code purpose} DEVELOPER marks developer evidence, kept
     * apart from test-stage evidence (FR-AGT-006); the run's job is a child of the session's job.
     */
    @Transactional
    public Started start(UUID actorId, UUID projectId, Kind kind, @Nullable String imageName, @Nullable String idempotencyKey,
            String purpose, @Nullable UUID agentSessionId, @Nullable UUID parentJobId) {
        return start(actorId, projectId, kind, imageName, idempotencyKey, purpose, agentSessionId, parentJobId, null);
    }

    /** A TEST run with commands the platform generated (test management); the source is read-only. */
    @Transactional
    public Started startTestRun(UUID actorId, UUID projectId, @Nullable String imageName, List<String> commands,
            String purpose, @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        if (commands.isEmpty()) {
            throw new Errors.RuleViolation("NO_COMMANDS", "A test run needs commands.");
        }
        return start(actorId, projectId, Kind.TEST, imageName, idempotencyKey, purpose, agentSessionId, parentJobId, commands);
    }

    /**
     * A SCAN run with commands the platform generated (security testing); the source is read-only.
     * {@code egress} lets the scanner reach an authorized target outside the sandbox through the
     * allowlisted proxy; otherwise the run has no network beyond its own test environment.
     */
    @Transactional
    public Started startScanRun(UUID actorId, UUID projectId, String imageName, List<String> commands, String purpose,
            boolean egress, @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        if (commands.isEmpty()) {
            throw new Errors.RuleViolation("NO_COMMANDS", "A scan run needs commands.");
        }
        return start(actorId, projectId, Kind.SCAN, imageName, idempotencyKey, purpose, agentSessionId, parentJobId, commands,
                egress);
    }

    /**
     * A RENDER run (document generation, SDD 10.2 step 4): commands generated by the platform, run in
     * the render image with no source attached and no network; inputs come from the documents module.
     */
    @Transactional
    public Started startRenderRun(UUID actorId, UUID projectId, String imageName, List<String> commands,
            @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        if (commands.isEmpty()) {
            throw new Errors.RuleViolation("NO_COMMANDS", "A render run needs commands.");
        }
        return start(actorId, projectId, Kind.RENDER, imageName, idempotencyKey, "DOCUMENTS", null, parentJobId, commands,
                false);
    }

    /**
     * A DEPLOY run (release deployment verification, REL-13): the platform's commands from the generated
     * installation instructions, on a read-only copy of the source, without network beyond the project's
     * own test environment.
     */
    @Transactional
    public Started startDeploymentRun(UUID actorId, UUID projectId, List<String> commands, @Nullable String idempotencyKey) {
        if (commands.isEmpty()) {
            throw new Errors.RuleViolation("NO_COMMANDS", "A deployment verification needs commands.");
        }
        return start(actorId, projectId, Kind.DEPLOY, null, idempotencyKey, "RELEASE", null, null, commands, false);
    }

    /** Hosts the egress proxy lets sandboxes reach (for external scan targets, FR-SCN-002). */
    public List<String> egressAllowlist() {
        return egress.proxy().map(p -> p.allowlist()).orElse(List.of());
    }

    public InputStream openEvidence(UUID runId, String name) {
        return store.evidence(runId).stream().filter(e -> e.name().equals(name)).findFirst()
                .map(e -> artifacts.open(e.storagePath()))
                .orElseThrow(() -> new Errors.NotFound("The evidence file"));
    }

    public java.util.Optional<String> activeImageDigest(String imageName) {
        return store.imageByName(imageName).filter(ImageRow::active).map(ImageRow::digest);
    }

    private Started start(UUID actorId, UUID projectId, Kind kind, @Nullable String imageName, @Nullable String idempotencyKey,
            String purpose, @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable List<String> explicit) {
        return start(actorId, projectId, kind, imageName, idempotencyKey, purpose, agentSessionId, parentJobId, explicit,
                kind != Kind.SCAN);
    }

    private Started start(UUID actorId, UUID projectId, Kind kind, @Nullable String imageName, @Nullable String idempotencyKey,
            String purpose, @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable List<String> explicit,
            boolean allowEgress) {
        ProjectDirectory.Commands commands = projects.commands(projectId).orElseThrow(() -> new Errors.NotFound("The project"));
        List<String> list = explicit != null ? explicit : kind == Kind.BUILD ? commands.build() : commands.test();
        if (list.isEmpty()) {
            throw new Errors.RuleViolation("NO_COMMANDS",
                    "Configure " + (kind == Kind.BUILD ? "build" : "test") + " commands in the project settings first.");
        }
        ImageRow image = (imageName == null || imageName.isBlank()
                ? store.activeByPurpose(kind.name()).or(() -> store.activeByPurpose("BUILD"))
                : store.imageByName(imageName))
                .filter(ImageRow::active)
                .filter(i -> !"PROXY".equals(i.purpose()))
                .orElseThrow(() -> new Errors.RuleViolation("NO_IMAGE", "No active registered image fits this run."));
        // Source is writable only for Developers (FR-EXE-008); test runs always read the source only.
        // Agent runs of the test and security stages never write the source, whoever requested them.
        SourceAccess access = kind == Kind.BUILD && ("MANUAL".equals(purpose) || "DEVELOPER".equals(purpose)) && capabilities.capabilitiesOf(List.of(actorId))
                .getOrDefault(actorId, java.util.Set.of()).contains(Capability.DEVELOPER)
                ? SourceAccess.READ_WRITE : SourceAccess.READ_ONLY;
        NetworkPolicy network = allowEgress && egress.proxy().filter(p -> !p.allowlist().isEmpty()).isPresent()
                ? NetworkPolicy.EGRESS_PROXY : NetworkPolicy.NONE;
        if (kind == Kind.SCAN && allowEgress && network == NetworkPolicy.NONE) {
            throw new Errors.RuleViolation("NO_EGRESS", "The scan target is outside the sandbox, but the egress proxy has no "
                    + "allowlist; an administrator adds the target host to it.");
        }
        UUID runId = Ids.newId();
        store.insertRun(runId, projectId, kind.name(), image.id(), json.writeValueAsString(list), access.name(), network.name(),
                actorId, clock.instant(), purpose, agentSessionId);
        JobView job = jobs.submit(JobRequest.of(switch (kind) {
                            case BUILD -> RunJobHandlers.BUILD_TYPE;
                            case TEST -> RunJobHandlers.TEST_TYPE;
                            case SCAN -> RunJobHandlers.SCAN_TYPE;
                            case RENDER -> RunJobHandlers.RENDER_TYPE;
                            case DEPLOY -> RunJobHandlers.DEPLOY_TYPE;
                        }, switch (kind) {
                            case BUILD -> ConcurrencyClass.BUILD;
                            case TEST -> ConcurrencyClass.TEST;
                            case SCAN -> ConcurrencyClass.SCAN;
                            case RENDER -> ConcurrencyClass.RENDER;
                            case DEPLOY -> ConcurrencyClass.BUILD;
                        },
                        json.writeValueAsString(Map.of("runId", runId.toString())))
                .forProject(projectId).requestedBy(actorId).withIdempotencyKey(idempotencyKey).withParent(parentJobId)
                .withMaxAttempts(2));
        store.attachJob(runId, job.id());
        audit.record(AuditEvent.byUser(actorId, "SANDBOX_RUN_REQUESTED", projectId,
                Map.of("runId", runId.toString(), "kind", kind.name(), "image", image.name(), "jobId", job.id().toString(),
                        "purpose", purpose),
                AuditEvent.Outcome.SUCCESS));
        return new Started(runId, job.id());
    }

    @Transactional(readOnly = true)
    public java.util.Optional<RunRow> runByJob(UUID jobId) {
        return store.runByJob(jobId);
    }

    @Transactional(readOnly = true)
    public List<RunRow> runs(UUID projectId) {
        return store.runs(projectId, 100);
    }

    @Transactional(readOnly = true)
    public RunRow run(UUID runId) {
        return store.run(runId).orElseThrow(() -> new Errors.NotFound("The run"));
    }

    @Transactional(readOnly = true)
    public List<EvidenceRow> evidence(UUID runId) {
        return store.evidence(runId);
    }

    public InputStream openLog(UUID runId) {
        return store.evidence(runId).stream().filter(e -> "LOG".equals(e.kind())).findFirst()
                .map(e -> artifacts.open(e.storagePath()))
                .orElseThrow(() -> new Errors.NotFound("The run log"));
    }

    /** Stores the log and reports of a finished run as write-once evidence with SHA-256 hashes. */
    @Transactional
    public String storeEvidence(RunRow run, RunResult result) throws IOException {
        String base = "evidence/" + run.projectId() + "/runs/" + run.id() + "/";
        Instant now = clock.instant();
        List<String> notes = new ArrayList<>();
        try (InputStream log = Files.newInputStream(result.logFile())) {
            StoredArtifact stored = artifacts.store(base + "output.log", log, Long.MAX_VALUE);
            store.insertEvidence(new EvidenceRow(run.id(), "LOG", "output.log", stored.relativePath(), stored.sha256(),
                    stored.sizeBytes(), now));
        } finally {
            Files.deleteIfExists(result.logFile());
        }
        if (result.reportsTar() != null) {
            try {
                int files = SafeTarExtractor.extract(result.reportsTar(), 5000, 200L * 1024 * 1024, (path, size, content) -> {
                    StoredArtifact stored = artifacts.store(base + "reports/" + path, content, size);
                    store.insertEvidence(new EvidenceRow(run.id(), "REPORT", "reports/" + path, stored.relativePath(),
                            stored.sha256(), stored.sizeBytes(), now));
                });
                if (files > 0) {
                    notes.add(files + " report file(s) kept");
                }
            } catch (SafeTarExtractor.UnsafeArchive e) {
                notes.add("Reports refused: " + e.getMessage());
            } finally {
                Files.deleteIfExists(result.reportsTar());
            }
        }
        return String.join("; ", notes);
    }
}
