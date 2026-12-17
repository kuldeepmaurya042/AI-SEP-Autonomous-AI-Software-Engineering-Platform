package com.aisep.execution.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.api.RunResult;
import com.aisep.execution.api.RunResult.Outcome;
import com.aisep.execution.api.RunSpec;
import com.aisep.execution.infrastructure.ExecutionProperties;
import com.aisep.execution.infrastructure.JdbcExecutionStore;
import com.aisep.execution.infrastructure.JdbcExecutionStore.ImageRow;
import com.aisep.execution.infrastructure.JdbcExecutionStore.RunRow;
import com.aisep.execution.spi.RunInputs;
import com.aisep.execution.spi.RunObserver;
import com.aisep.execution.spi.WorkspaceSink;
import com.aisep.execution.spi.WorkspaceSource;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.jobs.spi.RetryableJobException;
import java.io.IOException;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Job handlers for manual build and test runs. Each checks the requester's rights before starting,
 * every 30 seconds while the sandbox runs, and stops the sandbox if they are lost (BR-04, BR-05).
 * A non-zero exit is a result, not a failure; only infrastructure errors are retried, once (ERR-08).
 */
@Configuration(proxyBeanMethods = false)
class RunJobHandlers {

    static final String BUILD_TYPE = "execution.build";
    static final String TEST_TYPE = "execution.test";
    static final String SCAN_TYPE = "execution.scan";
    static final String RENDER_TYPE = "execution.render";
    static final String DEPLOY_TYPE = "execution.deploy";

    @Bean
    JobHandler buildRunHandler(Runner runner) {
        return handler(BUILD_TYPE, "BUILD_RUN", runner);
    }

    @Bean
    JobHandler testRunHandler(Runner runner) {
        return handler(TEST_TYPE, "TEST_EXECUTE", runner);
    }

    /** Scans re-check the scan right each step; an external target's authorization was consumed at the start. */
    @Bean
    JobHandler scanRunHandler(Runner runner) {
        return handler(SCAN_TYPE, "SCAN_SANDBOX_TARGET", runner);
    }

    /** Render runs belong to document generation; the requester must still be allowed to generate documents. */
    @Bean
    JobHandler renderRunHandler(Runner runner) {
        return handler(RENDER_TYPE, "DOCUMENT_GENERATE", runner);
    }

    /** Deployment verification belongs to release preparation. */
    @Bean
    JobHandler deployRunHandler(Runner runner) {
        return handler(DEPLOY_TYPE, "RELEASE_PREPARE", runner);
    }

    private static JobHandler handler(String type, String operation, Runner runner) {
        return new JobHandler() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public @Nullable String operation() {
                return operation;
            }

            @Override
            public JobOutcome handle(JobContext context) {
                return runner.run(context);
            }

            @Override
            public String retryPayload(String payloadJson) {
                return runner.retryPayload(payloadJson);
            }
        };
    }

    @Bean
    Runner sandboxRunner(JdbcExecutionStore store, ExecutionEnvironment environment, RunService runs,
            ObjectProvider<WorkspaceSource> workspaces, ObjectProvider<WorkspaceSink> sinks, ObjectProvider<RunInputs> inputs,
            ObjectProvider<RunObserver> observers, ExecutionProperties properties, AuditRecorder audit, JsonMapper json,
            Clock clock, MeterRegistry meters) {
        return new Runner(store, environment, runs, workspaces, sinks, inputs, observers, properties, audit, json, clock, meters);
    }

    static final class Runner {
        private final JdbcExecutionStore store;
        private final ExecutionEnvironment environment;
        private final RunService runs;
        private final ObjectProvider<WorkspaceSource> workspaces;
        private final ObjectProvider<WorkspaceSink> sinks;
        private final ObjectProvider<RunInputs> inputs;
        private final ObjectProvider<RunObserver> observers;
        private final ExecutionProperties properties;
        private final AuditRecorder audit;
        private final JsonMapper json;
        private final Clock clock;
        private final MeterRegistry meters;

        Runner(JdbcExecutionStore store, ExecutionEnvironment environment, RunService runs,
                ObjectProvider<WorkspaceSource> workspaces, ObjectProvider<WorkspaceSink> sinks, ObjectProvider<RunInputs> inputs,
                ObjectProvider<RunObserver> observers, ExecutionProperties properties, AuditRecorder audit, JsonMapper json,
                Clock clock, MeterRegistry meters) {
            this.meters = meters;
            this.store = store;
            this.environment = environment;
            this.runs = runs;
            this.workspaces = workspaces;
            this.sinks = sinks;
            this.inputs = inputs;
            this.observers = observers;
            this.properties = properties;
            this.audit = audit;
            this.json = json;
            this.clock = clock;
        }

        /**
         * A retry runs again in a new sandbox run copied from the failed one (ERR-13); the failed run, its
         * log and evidence are kept. Runs requested by another feature (test suite runs, scans, document
         * rendering, deployment verification) carry that feature's records, so they are started again
         * there, which creates fresh records.
         */
        String retryPayload(String payloadJson) {
            UUID runId = UUID.fromString(json.readTree(payloadJson).get("runId").asString());
            RunRow failed = store.run(runId).orElseThrow(() -> new com.aisep.shared.Errors.NotFound("The sandbox run"));
            if (!"MANUAL".equals(failed.purpose()) || failed.requestedBy() == null) {
                throw new com.aisep.shared.Errors.Conflict("RETRY_FROM_FEATURE", "This run belongs to "
                        + failed.purpose().toLowerCase(java.util.Locale.ROOT).replace('_', ' ')
                        + "; start it again from there so its records are created afresh.");
            }
            UUID retryRun = com.aisep.shared.Ids.newId();
            store.insertRun(retryRun, failed.projectId(), failed.kind(), failed.imageId(), failed.commandsJson(),
                    failed.sourceAccess(), failed.network(), failed.requestedBy(), clock.instant(), failed.purpose(), null);
            audit.record(AuditEvent.byUser(java.util.Objects.requireNonNull(failed.requestedBy()), "SANDBOX_RUN_RETRIED", failed.projectId(),
                    Map.of("runId", retryRun.toString(), "retryOf", runId.toString()), AuditEvent.Outcome.SUCCESS));
            return json.writeValueAsString(Map.of("runId", retryRun.toString()));
        }

        JobOutcome run(JobContext context) {
            UUID runId = UUID.fromString(json.readTree(context.payloadJson()).get("runId").asString());
            RunRow run = store.run(runId).orElseThrow(() -> new IllegalStateException("Run " + runId + " is missing"));
            if (run.jobId() == null) {
                store.attachJob(runId, context.jobId());
            }
            if ("FINISHED".equals(run.status())) {
                return JobOutcome.succeeded(result(run.outcome(), run.exitCode()));
            }
            ImageRow image = store.image(run.imageId()).filter(ImageRow::active).orElse(null);
            if (image == null) {
                finish(run, Outcome.INFRASTRUCTURE_ERROR, null, 0, null, "The image is no longer registered and active");
                return JobOutcome.failed("IMAGE_INACTIVE", "The sandbox image is no longer active.");
            }
            store.markRunning(runId, clock.instant());
            List<String> commands = List.of(json.readValue(run.commandsJson(), String[].class));
            // Render runs work on platform-supplied inputs only and never see the project source.
            boolean attachSource = !"RENDER".equals(run.kind());
            WorkspaceSource source = attachSource ? workspaces.getIfAvailable() : null;
            var workspace = source == null ? null : source.workspace(run.projectId()).orElse(null);
            boolean isBuild = "BUILD".equals(run.kind()) || "DEPLOY".equals(run.kind());
            if (source != null && workspace != null) {
                source.commit(run.projectId()).ifPresent(sha -> store.setCommit(runId, sha));
            }
            Map<String, com.aisep.execution.api.WorkspaceInput> folders = new HashMap<>();
            List<com.aisep.execution.api.ServiceSpec> services = new java.util.ArrayList<>();
            for (RunInputs provider : inputs) {
                provider.inputsFor(runId).ifPresent(i -> {
                    folders.putAll(i.folders());
                    services.addAll(i.services());
                });
            }
            RunSpec spec = new RunSpec(runId.toString(), run.projectId().toString(), image.digest(), commands, Map.of(),
                    workspace, RunSpec.SourceAccess.valueOf(run.sourceAccess()), RunSpec.NetworkPolicy.valueOf(run.network()),
                    new RunSpec.Limits(properties.memory().toBytes(), properties.cpus(), properties.pids(),
                            properties.tmpfs().toBytes(), isBuild ? properties.buildTimeout() : properties.testTimeout()),
                    folders, services);
            long[] lastCheck = {System.nanoTime()};
            RunResult result = environment.run(spec, new ExecutionEnvironment.RunControl() {
                @Override
                public boolean cancelRequested() {
                    if (System.nanoTime() - lastCheck[0] > 30_000_000_000L) {
                        lastCheck[0] = System.nanoTime();
                        context.checkAccess();
                    }
                    return context.cancelRequested();
                }

                @Override
                public void onOutput(String line) {
                    context.progress("output", Map.of("line", line.length() > 2000 ? line.substring(0, 2000) : line));
                }
            });
            if (result.outcome() == Outcome.INFRASTRUCTURE_ERROR && context.attempt() < 2) {
                try {
                    java.nio.file.Files.deleteIfExists(result.logFile());
                } catch (IOException ignored) {
                    // temporary file
                }
                throw new RetryableJobException("EXECUTION_HOST", result.detail());
            }
            String notes;
            try {
                notes = runs.storeEvidence(run, result);
            } catch (IOException e) {
                notes = "Evidence could not be stored: " + e.getMessage();
            }
            String detail = notes.isEmpty() ? result.detail() : result.detail() + "; " + notes;
            if (result.workspaceTar() != null) {
                detail += "; " + takeBack(run, result.workspaceTar());
            }
            if (workspace == null && attachSource) {
                detail += "; no source attached (the project has no repository yet)";
            }
            finish(run, result.outcome(), result.exitCode(), result.duration().toMillis(), result.peakMemoryBytes(), detail);
            // Results derived from the evidence (test executions) are recorded before the job ends, so a
            // waiting agent reads them as soon as it resumes.
            StringBuilder notes2 = new StringBuilder();
            for (RunObserver observer : observers) {
                try {
                    String note = observer.runFinished(runId);
                    if (note != null && !note.isBlank()) {
                        notes2.append("; ").append(note);
                    }
                } catch (RuntimeException e) {
                    notes2.append("; results not recorded: ").append(e.getMessage());
                }
            }
            if (!notes2.isEmpty()) {
                store.appendDetail(runId, notes2.toString());
            }
            return switch (result.outcome()) {
                case CANCELLED -> context.permissionRevoked()
                        ? JobOutcome.cancelledForPermission("The requester is no longer authorized")
                        : JobOutcome.cancelled("Cancelled");
                case INFRASTRUCTURE_ERROR -> JobOutcome.failed("EXECUTION_HOST", result.detail());
                default -> JobOutcome.succeeded(result(result.outcome().name(), result.exitCode()));
            };
        }

        /** Snapshot out: the Developer run's source tree goes back into the working copy, uncommitted. */
        private String takeBack(RunRow run, java.nio.file.Path tar) {
            WorkspaceSink sink = sinks.getIfAvailable();
            try {
                if (sink == null) {
                    return "changed source not taken back (no source control)";
                }
                if (run.requestedBy() == null) {
                    return "changed source not taken back (no requester)";
                }
                return sink.apply(run.projectId(), run.requestedBy(), tar, properties.maxWorkspaceEntries(), properties.maxWorkspaceSize().toBytes())
                        .describe();
            } catch (IOException | RuntimeException e) {
                return "changed source not taken back: " + e.getMessage();
            } finally {
                try {
                    java.nio.file.Files.deleteIfExists(tar);
                } catch (IOException ignored) {
                    // temporary file
                }
            }
        }

        private void finish(RunRow run, Outcome outcome, @Nullable Integer exit, long durationMs, @Nullable Long peak, String detail) {
            store.finish(run.id(), outcome.name(), exit, clock.instant(), durationMs, peak, detail);
            // aisep.sandbox.runs: count, duration and outcome per kind (NFR-OBS-02, SDD 16).
            Timer.builder("aisep.sandbox.runs").tag("kind", run.kind().toLowerCase(java.util.Locale.ROOT))
                    .tag("outcome", outcome.name().toLowerCase(java.util.Locale.ROOT)).description("Sandbox runs and their duration")
                    .register(meters).record(java.time.Duration.ofMillis(Math.max(0, durationMs)));
            Map<String, Object> target = new HashMap<>();
            target.put("runId", run.id().toString());
            target.put("outcome", outcome.name());
            if (exit != null) {
                target.put("exitCode", exit);
            }
            audit.record(new AuditEvent(run.requestedBy(), AuditEvent.ActorType.SYSTEM, "SANDBOX_RUN_FINISHED", run.projectId(),
                    target, AuditEvent.Outcome.SUCCESS));
        }

        private String result(@Nullable String outcome, @Nullable Integer exit) {
            Map<String, Object> r = new HashMap<>();
            r.put("outcome", outcome);
            r.put("exitCode", exit);
            return json.writeValueAsString(r);
        }
    }
}
