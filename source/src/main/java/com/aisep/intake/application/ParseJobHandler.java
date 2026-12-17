package com.aisep.intake.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.api.RunResult;
import com.aisep.execution.api.RunSpec;
import com.aisep.execution.api.SandboxImages;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.intake.infrastructure.IntakeProperties;
import com.aisep.intake.infrastructure.JdbcIntakeStore;
import com.aisep.intake.infrastructure.JdbcIntakeStore.FragmentRow;
import com.aisep.intake.infrastructure.JdbcIntakeStore.VersionRow;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.jobs.spi.RetryableJobException;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.shared.Ids;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parses one document version in the {@code parse} sandbox (FR-DOC-007..010, ADR-10): no network,
 * read-only input, size and time limits. The sandbox returns a JSON fragment list with source
 * references and OCR confidence, which is stored as untrusted extracted content.
 */
@Component
class ParseJobHandler implements JobHandler {

    static final String TYPE = "intake.parse";
    static final String IMAGE = "parse";
    private static final long MAX_RESULT = 64L * 1024 * 1024;

    private final JdbcIntakeStore store;
    private final ExecutionEnvironment environment;
    private final SandboxImages images;
    private final ArtifactStore artifacts;
    private final IntakeProperties properties;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    ParseJobHandler(JdbcIntakeStore store, ExecutionEnvironment environment, SandboxImages images, ArtifactStore artifacts,
            IntakeProperties properties, AuditRecorder audit, TransactionTemplate tx, JsonMapper json) {
        this.store = store;
        this.environment = environment;
        this.images = images;
        this.artifacts = artifacts;
        this.properties = properties;
        this.audit = audit;
        this.tx = tx;
        this.json = json;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public @Nullable String operation() {
        return "DOCUMENT_UPLOAD";
    }

    @Override
    public JobOutcome handle(JobContext context) {
        UUID versionId = UUID.fromString(json.readTree(context.payloadJson()).get("versionId").asString());
        VersionRow version = store.version(versionId).orElseThrow(() -> new IllegalStateException("Version missing"));
        String digest = images.activeDigest(IMAGE).orElse(null);
        if (digest == null) {
            store.setParse(versionId, "FAILED", "No active sandbox image named \"parse\" is registered.");
            return JobOutcome.failed("NO_PARSE_IMAGE", "No parsing image is registered.");
        }
        store.setParse(versionId, "RUNNING", null);
        String input = "input." + version.extension();
        WorkspaceInput workspace = visitor -> {
            try (InputStream in = artifacts.open(version.storagePath())) {
                visitor.file(input, version.sizeBytes(), false, in);
            }
        };
        RunSpec spec = new RunSpec(Ids.newId().toString(), context.projectId() == null ? "none" : context.projectId().toString(),
                digest, List.of("java -cp '/opt/tika/lib/*' /opt/aisep/Parse.java " + input + " " + version.extension()
                        + " /workspace/reports/fragments.json " + properties.ocrMinConfidence()),
                Map.of(), workspace, RunSpec.SourceAccess.READ_ONLY, RunSpec.NetworkPolicy.NONE,
                new RunSpec.Limits(properties.parseMemory().toBytes(), 2, 256, 512L * 1024 * 1024, properties.parseTimeout()));
        RunResult result = environment.run(spec, context::cancelRequested);
        try {
            if (result.outcome() == RunResult.Outcome.INFRASTRUCTURE_ERROR && context.attempt() < 2) {
                throw new RetryableJobException("EXECUTION_HOST", result.detail());
            }
            if (result.outcome() == RunResult.Outcome.CANCELLED) {
                store.setParse(versionId, "FAILED", "Parsing was cancelled.");
                return context.permissionRevoked() ? JobOutcome.cancelledForPermission("Permission revoked")
                        : JobOutcome.cancelled("Cancelled");
            }
            String fragmentsJson = result.reportsTar() == null ? null : readResult(result.reportsTar());
            if (result.outcome() != RunResult.Outcome.EXITED || result.exitCode() == null || result.exitCode() != 0
                    || fragmentsJson == null) {
                String detail = switch (result.outcome()) {
                    case TIMED_OUT -> "Parsing took longer than " + properties.parseTimeout() + ".";
                    case LIMIT_EXCEEDED -> "Parsing needed more memory than allowed.";
                    default -> "The parser did not finish: " + result.detail();
                };
                store.setParse(versionId, "FAILED", detail);
                return JobOutcome.failed("PARSE_FAILED", detail);
            }
            JsonNode root = json.readTree(fragmentsJson);
            String status = root.get("status").asString();
            String detail = root.get("detail").asString();
            JsonNode list = root.get("fragments");
            int count = Math.min(list.size(), properties.maxFragments());
            String finalStatus = list.size() > properties.maxFragments() ? "PARTIAL" : status;
            String finalDetail = list.size() > properties.maxFragments()
                    ? "Only the first " + properties.maxFragments() + " fragments were kept." : detail;
            tx.executeWithoutResult(s -> {
                store.deleteFragments(versionId);
                for (int i = 0; i < count; i++) {
                    JsonNode f = list.get(i);
                    store.insertFragment(new FragmentRow(Ids.newId(), versionId, i + 1, f.get("kind").asString(),
                            f.get("content").asString(), json.writeValueAsString(f.get("ref")),
                            f.has("confidence") ? f.get("confidence").asDouble() : null,
                            f.has("lowConfidence") && f.get("lowConfidence").asBoolean(),
                            "PARTIAL".equals(finalStatus) || (f.has("partial") && f.get("partial").asBoolean())));
                }
                store.setParse(versionId, finalStatus, finalDetail.isEmpty() ? null : finalDetail);
                audit.record(new AuditEvent(context.requestedBy(), AuditEvent.ActorType.SYSTEM, "DOCUMENT_PARSED", context.projectId(),
                        Map.of("versionId", versionId.toString(), "status", finalStatus, "fragments", count),
                        AuditEvent.Outcome.SUCCESS));
            });
            return JobOutcome.succeeded(json.writeValueAsString(Map.of("status", finalStatus, "fragments", count)));
        } finally {
            deleteQuietly(result.logFile());
            deleteQuietly(result.reportsTar());
        }
    }

    private static @Nullable String readResult(Path tar) {
        try (TarArchiveInputStream in = new TarArchiveInputStream(Files.newInputStream(tar))) {
            for (TarArchiveEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (e.isFile() && !e.isSymbolicLink() && e.getName().replaceFirst("^\\./", "").equals("fragments.json")) {
                    if (e.getSize() > MAX_RESULT) {
                        return null;
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    in.transferTo(out);
                    return out.toString(StandardCharsets.UTF_8);
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private static void deleteQuietly(@Nullable Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // temporary file
            }
        }
    }
}
