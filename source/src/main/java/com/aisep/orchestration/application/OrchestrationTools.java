package com.aisep.orchestration.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.approval.api.ApprovalView;
import com.aisep.approval.api.Approvals;
import com.aisep.approval.api.Checkpoint;
import com.aisep.orchestration.domain.ProposedTask;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore.TaskRow;
import com.aisep.requirements.api.ArchitectureQuery;
import com.aisep.shared.AisepException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Orchestrator and Developer planning tools (SDD 6.4). The Orchestrator only proposes; the engine
 * validates, schedules and enforces checkpoints (ADR-07).
 */
@Component
class OrchestrationTools implements ToolProvider {

    private final PlanService plans;
    private final ExecutionEngine engine;
    private final PreflightService preflight;
    private final JdbcOrchestrationStore store;
    private final Approvals approvals;
    private final ArchitectureQuery architecture;
    private final AccessDecisions access;
    private final JsonMapper json;

    OrchestrationTools(PlanService plans, ExecutionEngine engine, PreflightService preflight, JdbcOrchestrationStore store,
            Approvals approvals, ArchitectureQuery architecture, AccessDecisions access, JsonMapper json) {
        this.plans = plans;
        this.engine = engine;
        this.preflight = preflight;
        this.store = store;
        this.approvals = approvals;
        this.architecture = architecture;
        this.access = access;
        this.json = json;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("propose_plan", "Proposes the plan of tasks for the target scope. One capability per task (given by its "
                        + "stage); dependencies may only point to the same or an earlier stage. The platform validates it and "
                        + "replaces the active plan; finished tasks stay.", """
                        {"type":"object","properties":{"goal":{"type":"string"},"summary":{"type":"string"},
                          "tasks":{"type":"array","items":{"type":"object","properties":{
                            "key":{"type":"string","description":"Your key for dependencies, e.g. A1"},
                            "title":{"type":"string"},"description":{"type":"string"},
                            "stage":{"type":"string","enum":["ARCHITECTURE","DEVELOPMENT","TESTING","SECURITY_REVIEW","DOCUMENTATION"]},
                            "dependsOn":{"type":"array","items":{"type":"string"}},
                            "requirementKeys":{"type":"array","items":{"type":"string"}}},
                           "required":["key","title","description","stage"]}}},
                         "required":["goal","tasks"]}""",
                        Operation.PLAN_CREATE, Set.of()),
                new Tool("read_plan", "Reads the active plan, task statuses, stage statuses and the pre-flight check for the requester.",
                        "{\"type\":\"object\",\"properties\":{}}", Operation.PLAN_READ, Set.of()),
                new Tool("delegate_task", "Asks the engine to start a pending task as soon as dependencies and checkpoints allow.", """
                        {"type":"object","properties":{"taskKey":{"type":"string"}},"required":["taskKey"]}""",
                        Operation.PLAN_CREATE, Set.of()),
                new Tool("request_checkpoint", "Asks the project owner to review the current architecture or implementation plan.", """
                        {"type":"object","properties":{"checkpoint":{"type":"string","enum":["ARCHITECTURE","DEVELOPMENT_PLAN"]},
                          "summary":{"type":"string"}},"required":["checkpoint","summary"]}""",
                        Operation.PLAN_CREATE, Set.of()),
                new Tool("submit_implementation_plan", "Submits the implementation plan: items to implement, each linked to "
                        + "requirement IDs. A new submission is a new version.", """
                        {"type":"object","properties":{"summary":{"type":"string"},
                          "items":{"type":"array","items":{"type":"object","properties":{
                            "key":{"type":"string"},"title":{"type":"string"},"description":{"type":"string"},
                            "requirementKeys":{"type":"array","items":{"type":"string"}}},
                           "required":["key","title","requirementKeys"]}}},
                         "required":["summary","items"]}""",
                        Operation.DEV_PLAN_SUBMIT, Set.of()));
    }

    private static List<String> strings(JsonNode n) {
        List<String> out = new ArrayList<>();
        n.forEach(v -> out.add(v.asString("")));
        return out;
    }

    @Override
    public Result execute(Invocation call) {
        JsonNode in = json.readTree(call.inputJson());
        try {
            return switch (call.toolKey()) {
                case "propose_plan" -> {
                    List<ProposedTask> tasks = new ArrayList<>();
                    for (JsonNode t : in.path("tasks")) {
                        tasks.add(new ProposedTask(t.path("key").asString(""), t.path("title").asString(""),
                                t.path("description").asString(""), t.path("stage").asString(""),
                                t.path("capability").asString(null), strings(t.path("dependsOn")), strings(t.path("requirementKeys"))));
                    }
                    var plan = plans.propose(call.userId(), call.projectId(), call.sessionId(), in.path("goal").asString(""),
                            in.path("summary").asString(""), tasks);
                    String keys = store.tasks(call.projectId()).stream().filter(t -> plan.id().equals(t.planId()))
                            .map(t -> t.taskKey() + " " + t.title()).collect(Collectors.joining("; "));
                    yield Result.platform("Plan v" + plan.planVersion() + " accepted with tasks: " + keys + ". A user reviews the "
                            + "pre-flight check and starts execution.");
                }
                case "read_plan" -> Result.platform(readPlan(call));
                case "delegate_task" -> Result.platform(engine.delegate(call.userId(), call.projectId(), in.path("taskKey").asString("")));
                case "request_checkpoint" -> {
                    access.require(AccessRequest.of(call.userId(), Operation.PLAN_CREATE, call.projectId()));
                    Checkpoint cp = Checkpoint.valueOf(in.path("checkpoint").asString(""));
                    String type = cp == Checkpoint.ARCHITECTURE ? ArchitectureQuery.PACKAGE_ARTIFACT : ExecutionEngine.IMPLEMENTATION_PLAN;
                    String hash = cp == Checkpoint.ARCHITECTURE
                            ? (architecture.artifactCount(call.projectId()) == 0 ? null : architecture.packageHash(call.projectId()))
                            : plans.implementationPlanHash(call.projectId()).orElse(null);
                    if (hash == null) {
                        yield Result.error("Nothing to review yet for " + cp + ".");
                    }
                    ApprovalView v = approvals.request(call.projectId(), cp, type, call.projectId().toString(), hash,
                            in.path("summary").asString("Review requested by the Orchestrator"), call.userId());
                    yield Result.platform("Review requested (" + cp + ", approval " + v.id() + ").");
                }
                case "submit_implementation_plan" -> {
                    List<PlanService.ImplementationItem> items = new ArrayList<>();
                    for (JsonNode i : in.path("items")) {
                        items.add(new PlanService.ImplementationItem(i.path("key").asString(""), i.path("title").asString(""),
                                i.path("description").asString(""), strings(i.path("requirementKeys"))));
                    }
                    int v = plans.submitImplementationPlan(call.userId(), call.projectId(), call.sessionId(),
                            in.path("summary").asString(""), items);
                    yield Result.platform("Implementation plan version " + v + " saved with " + items.size() + " item(s).");
                }
                default -> Result.error("Unknown tool " + call.toolKey());
            };
        } catch (PlanService.PlanRejected e) {
            return Result.error("Plan not accepted:\n- " + String.join("\n- ", e.reasons()));
        } catch (AisepException e) {
            return Result.error("Not done: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error("Not done: " + e.getMessage());
        }
    }

    private String readPlan(Invocation call) {
        UUID p = call.projectId();
        StringBuilder sb = new StringBuilder();
        var plan = store.activePlan(p);
        sb.append(plan.map(pl -> "Active plan v" + pl.planVersion() + ": " + pl.goal()).orElse("No plan yet.")).append('\n');
        for (TaskRow t : store.tasks(p)) {
            if ("SUPERSEDED".equals(t.status())) {
                continue;
            }
            sb.append("- ").append(t.taskKey()).append(" [").append(t.stage()).append(", ").append(t.kind()).append(", ")
                    .append(t.status()).append("] ").append(t.title()).append('\n');
        }
        sb.append("Stages: ").append(store.stages(p).stream().map(s -> s.stage() + "=" + s.status()).collect(Collectors.joining(", ")))
                .append('\n');
        sb.append("Execution: ").append(store.state(p).map(s -> s.status() + (s.pauseReason() == null ? "" : " (" + s.pauseReason() + ")"))
                .orElse("not started")).append('\n');
        sb.append("Pre-flight for the requester: ").append(preflight.check(p, call.userId()).stages().stream()
                .map(r -> r.stage() + "=" + r.status()).collect(Collectors.joining(", "))).append('\n');
        return sb.toString();
    }
}
