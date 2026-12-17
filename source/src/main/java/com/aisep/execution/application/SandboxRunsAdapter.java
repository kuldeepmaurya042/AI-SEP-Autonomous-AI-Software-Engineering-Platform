package com.aisep.execution.application;

import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.infrastructure.JdbcExecutionStore.RunRow;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** {@link SandboxRuns} for other modules, over {@link RunService}. */
@Component
class SandboxRunsAdapter implements SandboxRuns {

    private final RunService runs;
    private final com.aisep.execution.api.ExecutionEnvironment environment;

    SandboxRunsAdapter(RunService runs, com.aisep.execution.api.ExecutionEnvironment environment) {
        this.runs = runs;
        this.environment = environment;
    }

    @Override
    public Started startScanRun(UUID actorId, UUID projectId, String imageName, List<String> commands, String purpose,
            boolean egress, @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        RunService.Started s = runs.startScanRun(actorId, projectId, imageName, commands, purpose, egress, agentSessionId,
                parentJobId, idempotencyKey);
        return new Started(s.runId(), s.jobId());
    }

    @Override
    public Started startRenderRun(UUID actorId, UUID projectId, String imageName, List<String> commands,
            @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        RunService.Started s = runs.startRenderRun(actorId, projectId, imageName, commands, parentJobId, idempotencyKey);
        return new Started(s.runId(), s.jobId());
    }

    @Override
    public Started startDeploymentRun(UUID actorId, UUID projectId, List<String> commands, @Nullable String idempotencyKey) {
        RunService.Started s = runs.startDeploymentRun(actorId, projectId, commands, idempotencyKey);
        return new Started(s.runId(), s.jobId());
    }

    @Override
    public List<String> egressAllowlist() {
        return runs.egressAllowlist();
    }

    /** Spools {@code docker save} to a temporary file so the archive's size is known, then streams it. */
    @Override
    public Optional<com.aisep.execution.api.WorkspaceInput> imageArchive(String imageName) {
        return runs.activeImageDigest(imageName).map(digest -> visitor -> {
            java.nio.file.Path tmp = java.nio.file.Files.createTempFile("aisep-image-", ".tar");
            try {
                try (InputStream in = environment.saveImage(digest)) {
                    java.nio.file.Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                try (InputStream in = java.nio.file.Files.newInputStream(tmp)) {
                    visitor.file("image.tar", java.nio.file.Files.size(tmp), false, in);
                }
            } finally {
                java.nio.file.Files.deleteIfExists(tmp);
            }
        });
    }

    @Override
    public Started startTestRun(UUID actorId, UUID projectId, @Nullable String imageName, List<String> commands, String purpose,
            @Nullable UUID agentSessionId, @Nullable UUID parentJobId, @Nullable String idempotencyKey) {
        RunService.Started s = runs.startTestRun(actorId, projectId, imageName, commands, purpose, agentSessionId, parentJobId,
                idempotencyKey);
        return new Started(s.runId(), s.jobId());
    }

    private static RunInfo info(RunRow r) {
        return new RunInfo(r.id(), r.projectId(), r.kind(), r.purpose(), r.status(), r.outcome(), r.exitCode(), r.commitSha(),
                r.durationMs(), r.detail(), r.requestedBy(), r.agentSessionId(), r.jobId(), r.createdAt(), r.finishedAt());
    }

    @Override
    public Optional<RunInfo> run(UUID runId) {
        try {
            return Optional.of(info(runs.run(runId)));
        } catch (com.aisep.shared.Errors.NotFound e) {
            return Optional.empty();
        }
    }

    @Override
    public List<RunInfo> recentRuns(UUID projectId) {
        return runs.runs(projectId).stream().map(SandboxRunsAdapter::info).toList();
    }

    @Override
    public List<Evidence> evidence(UUID runId) {
        return runs.evidence(runId).stream().map(e -> new Evidence(e.kind(), e.name(), e.sha256(), e.sizeBytes())).toList();
    }

    @Override
    public InputStream openEvidence(UUID runId, String name) {
        return runs.openEvidence(runId, name);
    }

    @Override
    public Optional<String> activeImageDigest(String imageName) {
        return runs.activeImageDigest(imageName);
    }
}
