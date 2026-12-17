package com.aisep.execution.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.application.ImageRegistry;
import com.aisep.execution.application.RunService;
import com.aisep.execution.infrastructure.EgressSettings;
import com.aisep.execution.infrastructure.JdbcExecutionStore.EvidenceRow;
import com.aisep.execution.infrastructure.JdbcExecutionStore.ImageRow;
import com.aisep.execution.infrastructure.JdbcExecutionStore.RunRow;
import com.aisep.execution.infrastructure.JdbcExecutionStore;
import com.aisep.identity.api.CurrentUser;
import com.aisep.platform.api.SettingsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Execution API (SDD 13.2 "Execution", "Admin: images"). */
@RestController
class ExecutionController {

    record RunRequest(@Nullable @Size(max = 41) String image) {}

    record RunView(UUID id, UUID projectId, @Nullable UUID jobId, String kind, List<String> commands, String sourceAccess,
            String network, String status, @Nullable String outcome, @Nullable Integer exitCode,
            java.time.@Nullable Instant startedAt, java.time.@Nullable Instant finishedAt, @Nullable Long durationMs,
            @Nullable Long peakMemoryBytes, @Nullable String detail, java.time.Instant createdAt, List<EvidenceRow> evidence,
            String purpose, @Nullable UUID agentSessionId) {}

    record ImageRequest(@NotBlank @Size(max = 41) String name, @NotBlank @Size(max = 300) String reference,
            @NotBlank @Size(max = 64) String purpose, @Nullable @Size(max = 1000) String description) {}

    record AllowlistBody(@NotNull @Size(max = 500) List<@Size(max = 253) String> hosts) {}

    record ExecutionStatus(boolean available, int registeredImages, boolean egressProxyRegistered, List<String> allowlist) {}

    private final RunService runs;
    private final ImageRegistry images;
    private final ExecutionEnvironment environment;
    private final EgressSettings egress;
    private final SettingsService settings;
    private final AuditRecorder audit;
    private final JsonMapper json;

    ExecutionController(RunService runs, ImageRegistry images, ExecutionEnvironment environment, EgressSettings egress,
            SettingsService settings, AuditRecorder audit, JsonMapper json) {
        this.runs = runs;
        this.images = images;
        this.environment = environment;
        this.egress = egress;
        this.settings = settings;
        this.audit = audit;
        this.json = json;
    }

    @PostMapping("/api/v1/projects/{id}/builds")
    @RequiresAccess(value = Operation.BUILD_RUN, projectIdParam = "id")
    ResponseEntity<RunService.Started> build(@PathVariable UUID id, @RequestBody(required = false) @Valid @Nullable RunRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key) {
        return accepted(runs.start(CurrentUser.require().userId(), id, RunService.Kind.BUILD, body == null ? null : body.image(), key));
    }

    @PostMapping("/api/v1/projects/{id}/test-runs")
    @RequiresAccess(value = Operation.TEST_EXECUTE, projectIdParam = "id")
    ResponseEntity<RunService.Started> test(@PathVariable UUID id, @RequestBody(required = false) @Valid @Nullable RunRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key) {
        return accepted(runs.start(CurrentUser.require().userId(), id, RunService.Kind.TEST, body == null ? null : body.image(), key));
    }

    private static ResponseEntity<RunService.Started> accepted(RunService.Started started) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).header("Location", "/api/v1/jobs/" + started.jobId()).body(started);
    }

    @GetMapping("/api/v1/projects/{id}/runs")
    @RequiresAccess(value = Operation.RUN_LOG_READ, projectIdParam = "id")
    List<RunView> list(@PathVariable UUID id) {
        return runs.runs(id).stream().map(r -> view(r, List.of())).toList();
    }

    @GetMapping("/api/v1/runs/{runId}")
    @RequiresAccess(value = Operation.RUN_LOG_READ, resourceType = "run", resourceIdParam = "runId")
    RunView get(@PathVariable UUID runId) {
        return view(runs.run(runId), runs.evidence(runId));
    }

    @GetMapping(value = "/api/v1/runs/{runId}/log", produces = MediaType.TEXT_PLAIN_VALUE)
    @RequiresAccess(value = Operation.RUN_LOG_READ, resourceType = "run", resourceIdParam = "runId")
    ResponseEntity<InputStreamResource> log(@PathVariable UUID runId) {
        // SEC-61: a download, never rendered by the browser; the UI reads it with fetch.
        return ResponseEntity.ok().contentType(new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8))
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        org.springframework.http.ContentDisposition.attachment().filename("run-" + runId + ".log").build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(new InputStreamResource(runs.openLog(runId)));
    }

    // Administration -------------------------------------------------------------------------------

    @GetMapping("/api/v1/admin/sandbox-images")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    List<ImageRow> images() {
        return images.list();
    }

    @PostMapping("/api/v1/admin/sandbox-images")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ResponseEntity<ImageRow> register(@Valid @RequestBody ImageRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(images.register(CurrentUser.require().userId(), body.name(),
                body.reference(), body.purpose(), body.description() == null ? "" : body.description()));
    }

    @PostMapping("/api/v1/admin/sandbox-images/{imageId}/activate")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ImageRow activate(@PathVariable UUID imageId) {
        return images.setActive(CurrentUser.require().userId(), imageId, true);
    }

    @PostMapping("/api/v1/admin/sandbox-images/{imageId}/deactivate")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ImageRow deactivate(@PathVariable UUID imageId) {
        return images.setActive(CurrentUser.require().userId(), imageId, false);
    }

    @GetMapping("/api/v1/admin/execution/status")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    ExecutionStatus status() {
        return new ExecutionStatus(environment.available(), images.list().size(), egress.proxy().isPresent(), egress.allowlist());
    }

    @PutMapping("/api/v1/admin/execution/egress-allowlist")
    @RequiresAccess(Operation.PLATFORM_CONFIG)
    List<String> setAllowlist(@Valid @RequestBody AllowlistBody body) {
        List<String> hosts = EgressSettings.validate(body.hosts());
        UUID actor = CurrentUser.require().userId();
        List<String> old = egress.allowlist();
        settings.put(EgressSettings.ALLOWLIST_SETTING, hosts, actor);
        audit.record(AuditEvent.byUser(actor, "EGRESS_ALLOWLIST_CHANGED", null, Map.of("old", old, "new", hosts),
                AuditEvent.Outcome.SUCCESS));
        return hosts;
    }

    private RunView view(RunRow r, List<EvidenceRow> evidence) {
        return new RunView(r.id(), r.projectId(), r.jobId(), r.kind(), List.of(json.readValue(r.commandsJson(), String[].class)),
                r.sourceAccess(), r.network(), r.status(), r.outcome(), r.exitCode(), r.startedAt(), r.finishedAt(),
                r.durationMs(), r.peakMemoryBytes(), r.detail(), r.createdAt(), evidence, r.purpose(), r.agentSessionId());
    }

    /** Server-side project resolution for runs (SEC-02). */
    @Component
    static class RunResolver implements ProjectResolver {
        private final JdbcExecutionStore store;

        RunResolver(JdbcExecutionStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "run";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.projectOfRun(UUID.fromString(resourceId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
