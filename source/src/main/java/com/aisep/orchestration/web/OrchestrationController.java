package com.aisep.orchestration.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.agent.api.AgentSessions;
import com.aisep.ai.api.AgentRole;
import com.aisep.identity.api.CurrentUser;
import com.aisep.orchestration.application.ExecutionEngine;
import com.aisep.orchestration.application.PlanService;
import com.aisep.orchestration.application.PreflightService;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.TaskRow;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Orchestration API (SDD 13.2 "Orchestration"). */
@RestController
class OrchestrationController {

    record PlanRequest(@NotBlank @Size(max = 20_000) String goal) {}

    record TaskView(String key, String kind, String title, String description, String stage, String capability, String status,
            JsonNode requirementKeys, List<String> dependsOn, @Nullable UUID sessionId, @Nullable UUID jobId, int attempts,
            @Nullable String result, int cycle, Instant createdAt, @Nullable Instant startedAt, @Nullable Instant finishedAt) {}

    record PlanView(@Nullable Map<String, Object> plan, List<TaskView> tasks) {}

    private final ExecutionEngine engine;
    private final PreflightService preflight;
    private final JdbcOrchestrationStore store;
    private final AgentSessions sessions;
    private final ProjectDirectory projects;
    private final JsonMapper json;

    OrchestrationController(ExecutionEngine engine, PreflightService preflight, JdbcOrchestrationStore store,
            AgentSessions sessions, ProjectDirectory projects, JsonMapper json) {
        this.engine = engine;
        this.preflight = preflight;
        this.store = store;
        this.sessions = sessions;
        this.projects = projects;
        this.json = json;
    }

    private static UUID actor() {
        return CurrentUser.require().userId();
    }

    /** Asks the Orchestrator agent for a plan; it runs as a job (FR-ORC-007). */
    @PostMapping("/api/v1/projects/{id}/plans")
    @RequiresAccess(value = Operation.PLAN_CREATE, projectIdParam = "id")
    ResponseEntity<AgentSessions.Started> requestPlan(@PathVariable UUID id, @Valid @RequestBody PlanRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        ProjectSummary p = projects.find(id).orElseThrow(() -> new Errors.NotFound("The project"));
        if (!PlanService.PLANNABLE.contains(p.state())) {
            throw new Errors.RuleViolation("NOT_PLANNABLE", "Plans are made after the requirements baseline is approved (BR-22).");
        }
        String goal = "Plan the work for this project's target scope " + p.targetScope() + ". Read the baseline and the current "
                + "plan, then propose a plan with propose_plan.\n\nThe user asks: " + body.goal();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(sessions.start(actor(), id, AgentRole.ORCHESTRATOR, goal, null, key));
    }

    @GetMapping("/api/v1/projects/{id}/plan")
    @RequiresAccess(value = Operation.PLAN_READ, projectIdParam = "id")
    PlanView plan(@PathVariable UUID id) {
        Map<UUID, String> keys = new HashMap<>();
        List<TaskRow> tasks = store.tasks(id);
        tasks.forEach(t -> keys.put(t.id(), t.taskKey()));
        Map<UUID, List<String>> deps = new HashMap<>();
        for (UUID[] d : store.dependencies(id)) {
            deps.computeIfAbsent(d[0], k -> new ArrayList<>()).add(keys.get(d[1]));
        }
        List<TaskView> views = tasks.stream().map(t -> new TaskView(t.taskKey(), t.kind(), t.title(), t.description(), t.stage(),
                t.capability(), t.status(), json.readTree(t.requirementKeysJson()), deps.getOrDefault(t.id(), List.of()),
                t.assignedSessionId(), t.jobId(), t.attempts(), t.result(), t.cycle(), t.createdAt(), t.startedAt(), t.finishedAt()))
                .toList();
        Map<String, Object> plan = store.activePlan(id).map(pl -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", pl.planVersion());
            m.put("goal", pl.goal());
            m.put("summary", pl.summary());
            m.put("proposedBy", pl.proposedBy());
            m.put("agentSessionId", pl.agentSessionId());
            m.put("createdAt", pl.createdAt());
            return m;
        }).orElse(null);
        return new PlanView(plan, views);
    }

    @GetMapping("/api/v1/projects/{id}/preflight")
    @RequiresAccess(value = Operation.PLAN_READ, projectIdParam = "id")
    PreflightService.Report preflight(@PathVariable UUID id) {
        return preflight.check(id, actor());
    }

    @PostMapping("/api/v1/projects/{id}/preflight/confirm")
    @RequiresAccess(value = Operation.EXECUTION_CONTROL, projectIdParam = "id")
    PreflightService.Report confirm(@PathVariable UUID id) {
        return engine.confirmAndStart(actor(), id);
    }

    @PostMapping("/api/v1/projects/{id}/execution/pause")
    @RequiresAccess(value = Operation.EXECUTION_CONTROL, projectIdParam = "id")
    Map<String, Object> pause(@PathVariable UUID id) {
        engine.pause(actor(), id);
        return execution(id);
    }

    @PostMapping("/api/v1/projects/{id}/execution/resume")
    @RequiresAccess(value = Operation.EXECUTION_CONTROL, projectIdParam = "id")
    Map<String, Object> resume(@PathVariable UUID id) {
        engine.resume(actor(), id);
        return execution(id);
    }

    @GetMapping("/api/v1/projects/{id}/execution")
    @RequiresAccess(value = Operation.PLAN_READ, projectIdParam = "id")
    Map<String, Object> execution(@PathVariable UUID id) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", engine.state(id).orElse(null));
        m.put("stages", engine.stages(id));
        return m;
    }

    @GetMapping("/api/v1/projects/{id}/implementation-plan")
    @RequiresAccess(value = Operation.PLAN_READ, projectIdParam = "id")
    ResponseEntity<Map<String, Object>> implementationPlan(@PathVariable UUID id) {
        return store.latestImplementationPlan(id).map(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", p.versionNo());
            m.put("summary", p.summary());
            m.put("items", json.readTree(p.itemsJson()));
            m.put("inputs", json.readTree(p.inputsJson()));
            m.put("agentSessionId", p.agentSessionId());
            m.put("createdAt", p.createdAt());
            return ResponseEntity.ok(m);
        }).orElse(ResponseEntity.noContent().build());
    }

    @GetMapping("/api/v1/projects/{id}/delivery-summary")
    @RequiresAccess(value = Operation.PLAN_READ, projectIdParam = "id")
    ResponseEntity<Map<String, Object>> deliverySummary(@PathVariable UUID id) {
        return engine.latestSummary(id).map(ResponseEntity::ok).orElse(ResponseEntity.noContent().build());
    }
}
