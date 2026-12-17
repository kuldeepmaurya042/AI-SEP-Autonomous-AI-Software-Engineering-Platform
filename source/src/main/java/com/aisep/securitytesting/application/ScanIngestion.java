package com.aisep.securitytesting.application;

import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.api.ServiceSpec;
import com.aisep.execution.api.WorkspaceInput;
import com.aisep.execution.spi.RunInputs;
import com.aisep.execution.spi.RunObserver;
import com.aisep.securitytesting.application.ScopeService.Target;
import com.aisep.securitytesting.domain.FindingNormalizers;
import com.aisep.securitytesting.domain.NormalizedFinding;
import com.aisep.securitytesting.domain.ScanTool;
import com.aisep.securitytesting.domain.TargetType;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScopeRow;
import com.aisep.testing.api.TestEnvironments;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Supplies a scan run's inputs when its sandbox starts (the test environment's services, an image
 * archive, an authentication value) and reads the tool's report when the run's evidence is stored
 * (FR-SCN-004). No report means the tool did not run; the scan records why, from the run's own
 * {@code AISEP:} messages or its outcome.
 */
@Component
class ScanIngestion implements RunInputs, RunObserver {

    private final JdbcSecurityStore store;
    private final ScopeService scopes;
    private final FindingService findings;
    private final TestEnvironments environments;
    private final SandboxRuns runs;
    private final JsonMapper json;
    private final Clock clock;
    private final SecurityProperties properties;

    ScanIngestion(JdbcSecurityStore store, ScopeService scopes, FindingService findings, TestEnvironments environments,
            SandboxRuns runs, JsonMapper json, Clock clock, SecurityProperties properties) {
        this.store = store;
        this.scopes = scopes;
        this.findings = findings;
        this.environments = environments;
        this.runs = runs;
        this.json = json;
        this.clock = clock;
        this.properties = properties;
    }

    private Optional<Target> target(ScanRow scan) {
        ScopeRow scope = store.scope(scan.scopeId()).orElseThrow();
        String ref = json.readTree(scan.targetJson()).path("ref").asString("");
        String type = json.readTree(scan.targetJson()).path("type").asString("");
        return scopes.targets(scope).stream().filter(t -> t.ref().equals(ref) && t.type().equals(type)).findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Inputs> inputsFor(UUID runId) {
        return store.scanByRun(runId).map(scan -> {
            Target t = target(scan).orElseThrow();
            Map<String, WorkspaceInput> folders = new LinkedHashMap<>();
            List<ServiceSpec> services = List.of();
            switch (TargetType.valueOf(t.type())) {
                case TEST_ENVIRONMENT -> {
                    services = environments.resolve(scan.projectId(), t.ref()).services();
                    if (t.authSealed() != null) {
                        byte[] value = scopes.authValue(store.scope(scan.scopeId()).orElseThrow(), t).getBytes(StandardCharsets.UTF_8);
                        folders.put("scanauth", visitor -> visitor.file("value", value.length, false,
                                new ByteArrayInputStream(value)));
                    }
                }
                case IMAGE -> folders.put("image", runs.imageArchive(t.ref()).orElseThrow(() -> new IllegalStateException(
                        "The image " + t.ref() + " is no longer registered")));
                default -> {
                    // the source snapshot is mounted by the sandbox itself
                }
            }
            return new Inputs(folders, services);
        });
    }

    private List<String> notes(UUID runId) {
        List<String> out = new ArrayList<>();
        for (SandboxRuns.Evidence ev : runs.evidence(runId)) {
            if (!"LOG".equals(ev.kind())) {
                continue;
            }
            try (InputStream in = runs.openEvidence(runId, ev.name())) {
                for (String line : new String(in.readNBytes(2_000_000), StandardCharsets.UTF_8).split("\n")) {
                    int i = line.indexOf("AISEP: ");
                    if (i >= 0 && out.size() < 10) {
                        out.add(line.substring(i + 7).strip());
                    }
                }
            } catch (IOException | RuntimeException e) {
                out.add("The run log could not be read.");
            }
        }
        return out;
    }

    @Override
    @Transactional
    public @Nullable String runFinished(UUID runId) {
        ScanRow scan = store.scanByRun(runId).orElse(null);
        if (scan == null || !"RUNNING".equals(scan.status())) {
            return null;
        }
        SandboxRuns.RunInfo run = runs.run(runId).orElseThrow();
        ScanTool tool = ScanTool.valueOf(scan.tool());
        String reportName = ScanCommands.report(tool);
        List<String> notes = notes(runId);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("runOutcome", run.outcome());
        summary.put("exitCode", run.exitCode());
        summary.put("commit", run.commitSha());
        summary.put("notes", notes);
        Optional<SandboxRuns.Evidence> report = runs.evidence(runId).stream()
                .filter(e -> "REPORT".equals(e.kind()) && e.name().equals(reportName)).findFirst();
        if (report.isEmpty() || report.get().sizeBytes() > properties.maxReportMegabytes() * 1024L * 1024L) {
            summary.put("ran", false);
            summary.put("reason", report.isPresent() ? "The report is larger than the configured limit."
                    : !notes.isEmpty() ? notes.get(0) : "The tool wrote no report (run " + run.outcome()
                            + (run.exitCode() == null ? "" : ", exit code " + run.exitCode()) + ").");
            store.finishScan(scan.id(), "NOT_RUN", json.writeValueAsString(summary), clock.instant());
            return tool + " did not run: " + summary.get("reason");
        }
        List<NormalizedFinding> found;
        try (InputStream in = runs.openEvidence(runId, reportName)) {
            found = switch (tool.family()) {
                case "ZAP" -> FindingNormalizers.zap(in, tool.name(), json);
                case "TRIVY" -> FindingNormalizers.trivy(in, tool.name(), json);
                default -> FindingNormalizers.dependencyCheck(in, tool.name(), json);
            };
        } catch (FindingNormalizers.UnreadableReport e) {
            summary.put("ran", false);
            summary.put("reason", reportName + " " + e.getMessage() + ".");
            store.finishScan(scan.id(), "NOT_RUN", json.writeValueAsString(summary), clock.instant());
            return tool + ": " + summary.get("reason");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        FindingService.Recorded r = findings.recordFromScan(scan, found, reportName);
        summary.put("ran", true);
        summary.put("report", Map.of("name", reportName, "sha256", report.get().sha256()));
        summary.put("findings", r.total());
        summary.put("created", r.created());
        summary.put("seenAgain", r.seenAgain());
        summary.put("reopened", r.reopened());
        summary.put("closed", r.closed());
        store.finishScan(scan.id(), "INGESTED", json.writeValueAsString(summary), clock.instant());
        return tool + ": " + r.total() + " findings (" + r.created().size() + " new" + (r.closed().isEmpty() ? ""
                : ", verified fixed: " + String.join(", ", r.closed())) + (r.reopened().isEmpty() ? ""
                        : ", reopened: " + String.join(", ", r.reopened())) + ")";
    }
}
