package com.aisep.orchestration.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.documents.spi.DocumentSource;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.TaskRow;
import com.aisep.traceability.spi.TraceSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Orchestration records for generated documents and trace links: the active plan and its tasks,
 * execution progress by stage, the Developer's implementation plan and the delivery summary. Each
 * task is linked to its requirements and to the job that ran it.
 */
@Component
class OrchestrationDocumentSource implements DocumentSource, TraceSource {

    private final JdbcOrchestrationStore store;
    private final JsonMapper json;

    OrchestrationDocumentSource(JdbcOrchestrationStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    public Set<String> datasets() {
        return Set.of("orchestration.plan", "orchestration.progress", "orchestration.implementation_plan",
                "orchestration.delivery");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dataset> dataset(UUID projectId, String name) {
        return Optional.ofNullable(switch (name) {
            case "orchestration.plan" -> plan(projectId);
            case "orchestration.progress" -> progress(projectId);
            case "orchestration.implementation_plan" -> implementationPlan(projectId);
            case "orchestration.delivery" -> delivery(projectId);
            default -> null;
        });
    }

    private List<String> keys(String jsonArray) {
        List<String> out = new ArrayList<>();
        json.readTree(jsonArray).forEach(n -> out.add(n.asString("")));
        return out;
    }

    private Dataset plan(UUID projectId) {
        var plan = store.activePlan(projectId);
        if (plan.isEmpty()) {
            return Dataset.unavailable("orchestration.plan", "Plan", "No plan has been accepted yet.");
        }
        List<List<String>> rows = new ArrayList<>();
        for (TaskRow t : store.tasks(projectId)) {
            rows.add(List.of(t.taskKey(), t.title(), t.stage(), t.capability(), t.status(), String.join(", ", keys(t.requirementKeysJson())),
                    String.valueOf(t.cycle()), t.startedAt() == null ? "" : t.startedAt().toString(),
                    t.finishedAt() == null ? "" : t.finishedAt().toString()));
        }
        String text = "Plan version " + plan.get().planVersion() + " (" + plan.get().status() + "). Goal: " + plan.get().goal()
                + "\n\n" + plan.get().summary();
        return Dataset.of("orchestration.plan", "Plan and tasks", List.of("Task", "Title", "Stage", "Capability", "Status",
                "Requirements", "Cycle", "Started", "Finished"), rows, text, List.of(), List.of());
    }

    private Dataset progress(UUID projectId) {
        var state = store.state(projectId);
        var stages = store.stages(projectId);
        if (state.isEmpty() && stages.isEmpty()) {
            return Dataset.unavailable("orchestration.progress", "Progress", "Execution has not started.");
        }
        List<List<String>> rows = stages.stream().map(s -> List.of(s.stage(), s.status(), s.reason() == null ? "" : s.reason(),
                s.updatedAt().toString())).toList();
        String text = state.map(s -> "Execution is " + s.status() + " since " + s.startedAt() + (s.pauseReason() == null ? ""
                : "; paused: " + s.pauseReason()) + ". Fix cycles: " + s.fixCycles() + "."
                + (s.pendingCheckpoint() == null ? "" : " Waiting for checkpoint " + s.pendingCheckpoint() + "."))
                .orElse("Execution has not started.");
        List<TaskRow> tasks = store.tasks(projectId);
        long done = tasks.stream().filter(t -> "SUCCEEDED".equals(t.status()) || "DONE".equals(t.status())).count();
        text += " Tasks: " + tasks.size() + " in total, " + done + " finished.";
        return Dataset.of("orchestration.progress", "Progress by stage", List.of("Stage", "Status", "Reason", "Updated"), rows,
                text, List.of(), List.of());
    }

    private Dataset implementationPlan(UUID projectId) {
        var p = store.latestImplementationPlan(projectId);
        if (p.isEmpty()) {
            return Dataset.unavailable("orchestration.implementation_plan", "Implementation plan",
                    "The Developer has not submitted an implementation plan.");
        }
        List<List<String>> rows = new ArrayList<>();
        for (JsonNode i : json.readTree(p.get().itemsJson())) {
            List<String> reqs = new ArrayList<>();
            i.path("requirementKeys").forEach(k -> reqs.add(k.asString("")));
            rows.add(List.of(i.path("key").asString(""), i.path("title").asString(""), i.path("description").asString(""),
                    String.join(", ", reqs)));
        }
        return Dataset.of("orchestration.implementation_plan", "Implementation plan (version " + p.get().versionNo() + ")",
                List.of("Item", "Title", "Description", "Requirements"), rows, p.get().summary(), List.of(), List.of());
    }

    private Dataset delivery(UUID projectId) {
        var s = store.latestSummary(projectId);
        if (s.isEmpty()) {
            return Dataset.unavailable("orchestration.delivery", "Delivery summary", "Execution has not finished yet.");
        }
        List<List<String>> rows = new ArrayList<>();
        for (var e : json.readTree(s.get().contentJson()).properties()) {
            JsonNode v = e.getValue();
            String value = v.isValueNode() ? v.asString("") : v.toString();
            rows.add(List.of(e.getKey(), value.length() > 2000 ? value.substring(0, 2000) + "…" : value));
        }
        return Dataset.table("orchestration.delivery", "Delivery summary (" + s.get().createdAt().toString().substring(0, 10) + ")",
                List.of("Item", "Value"), rows, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public List<Link> links(UUID projectId) {
        List<Link> out = new ArrayList<>();
        for (TaskRow t : store.tasks(projectId)) {
            for (String k : keys(t.requirementKeysJson())) {
                out.add(new Link("TASK", t.taskKey(), "REQUIREMENT", k, "IMPLEMENTS", t.title()));
            }
            if (t.jobId() != null) {
                out.add(new Link("TASK", t.taskKey(), "JOB", t.jobId().toString(), "RUN_AS", ""));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Node> nodes(UUID projectId) {
        return store.tasks(projectId).stream().map(t -> new Node("TASK", t.taskKey(), t.title(), t.status())).toList();
    }
}
