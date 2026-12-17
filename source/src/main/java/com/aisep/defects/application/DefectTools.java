package com.aisep.defects.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.defects.domain.IssueLifecycle.Acting;
import com.aisep.defects.infrastructure.JdbcDefectStore;
import com.aisep.defects.infrastructure.JdbcDefectStore.DefectRow;
import com.aisep.defects.infrastructure.JdbcDefectStore.Filter;
import com.aisep.shared.AisepException;
import com.aisep.testing.api.TestQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Defect tools (SDD 6.4). The tool's operation is only the first gate: {@link DefectService} decides
 * per transition what the calling role may do (BR-31), so the Developer agent can move a defect to
 * IN_PROGRESS and FIXED but never close, reject, defer or accept it.
 */
@Component
class DefectTools implements ToolProvider {

    private final DefectService defects;
    private final TestQuery tests;
    private final JsonMapper json;

    DefectTools(DefectService defects, TestQuery tests, JsonMapper json) {
        this.defects = defects;
        this.tests = tests;
        this.json = json;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("read_defects", "Reads the project's defects: part 'list' (optionally filtered by status, or "
                        + "assignedToMe) or part 'defect' with a key (details, links and history).", """
                        {"type":"object","properties":{"part":{"type":"string","enum":["list","defect"]},
                         "key":{"type":"string","description":"DEF-0001, for part 'defect'"},
                         "status":{"type":"array","items":{"type":"string"}},
                         "assignedToMe":{"type":"boolean"}},"required":["part"]}""",
                        Operation.DEFECT_READ, Set.of(ContentScope.REQ_DOCS)),
                new Tool("create_defect", "Raises a defect. With executionId (or caseKey, using the case's latest "
                        + "execution) of a FAIL or BLOCKED execution it is pre-filled and linked to the case, execution, run, "
                        + "commit and requirements.", """
                        {"type":"object","properties":{"title":{"type":"string"},"description":{"type":"string"},
                         "severity":{"type":"string","enum":["CRITICAL","HIGH","MEDIUM","LOW","INFORMATIONAL"]},
                         "stepsToReproduce":{"type":"string"},"expected":{"type":"string"},"actual":{"type":"string"},
                         "environment":{"type":"string"},"requirementKeys":{"type":"array","items":{"type":"string"}},
                         "executionId":{"type":"string"},"caseKey":{"type":"string"}},"required":["severity"]}""",
                        Operation.DEFECT_RAISE, Set.of()),
                new Tool("update_defect", "Moves a defect along its lifecycle or links it. Give key and either 'to' (the next "
                        + "status, with comment, fixCommit or executionId as the transition needs) or 'link' {type, target}.", """
                        {"type":"object","properties":{"key":{"type":"string"},
                         "to":{"type":"string","enum":["ASSIGNED","IN_PROGRESS","FIXED","CLOSED","REOPENED","REJECTED",
                           "DEFERRED","ACCEPTED_RISK"]},
                         "comment":{"type":"string"},"fixCommit":{"type":"string"},"executionId":{"type":"string"},
                         "assignee":{"type":"string","description":"User ID of the Developer, for ASSIGNED"},
                         "link":{"type":"object","properties":{"type":{"type":"string",
                           "enum":["REQUIREMENT","TEST_CASE","EXECUTION","COMMIT","RUN"]},"target":{"type":"string"}},
                           "required":["type","target"]}},"required":["key"]}""",
                        Operation.DEFECT_READ, Set.of()));
    }

    static @Nullable Acting acting(String role) {
        return switch (role) {
            case "DEVELOPER" -> Acting.DEVELOPER_AGENT;
            case "TESTER" -> Acting.TESTER_AGENT;
            case "SECURITY_TESTER" -> Acting.SECURITY_TESTER_AGENT;
            default -> null;
        };
    }

    private static @Nullable String opt(JsonNode n, String field) {
        return n.path(field).isString() && !n.path(field).asString().isBlank() ? n.path(field).asString() : null;
    }

    private static @Nullable UUID uuid(@Nullable String s) {
        if (s == null) {
            return null;
        }
        try {
            return UUID.fromString(s.strip());
        } catch (IllegalArgumentException e) {
            throw new com.aisep.shared.Errors.BadRequest("INVALID_ID", s + " is not an ID.");
        }
    }

    @Override
    public Result execute(Invocation inv) {
        JsonNode in;
        try {
            in = json.readTree(inv.inputJson());
        } catch (RuntimeException e) {
            return Result.error("The input is not valid JSON.");
        }
        Acting acting = acting(inv.role());
        if (acting == null) {
            return Result.error("The " + inv.role() + " agent does not work on defects.");
        }
        try {
            return switch (inv.toolKey()) {
                case "read_defects" -> read(inv, in);
                case "create_defect" -> {
                    UUID exec = uuid(opt(in, "executionId"));
                    if (exec == null && opt(in, "caseKey") != null) {
                        exec = tests.latestExecution(inv.projectId(), opt(in, "caseKey")).map(TestQuery.ExecutionInfo::id)
                                .orElseThrow(() -> new com.aisep.shared.Errors.BadRequest("NO_EXECUTION",
                                        opt(in, "caseKey") + " has no execution."));
                    }
                    List<String> keys = new ArrayList<>();
                    in.path("requirementKeys").forEach(k -> keys.add(k.asString()));
                    DefectRow d = defects.create(inv.userId(), acting, inv.projectId(), new DefectService.NewDefect(
                            opt(in, "title"), opt(in, "description"), opt(in, "severity"), opt(in, "stepsToReproduce"),
                            opt(in, "expected"), opt(in, "actual"), opt(in, "environment"), keys, exec, null), inv.sessionId(),
                            inv.jobId());
                    yield Result.platform("Raised " + d.defectKey() + " (" + d.severity() + "): " + d.title() + ".");
                }
                case "update_defect" -> {
                    DefectRow d = defects.byKey(inv.projectId(), in.path("key").asString(""));
                    if (in.path("link").isObject()) {
                        defects.addLink(inv.userId(), d.id(), in.path("link").path("type").asString(""),
                                in.path("link").path("target").asString(""));
                        yield Result.platform("Linked.");
                    }
                    if (opt(in, "to") == null) {
                        yield Result.error("Give 'to' or 'link'.");
                    }
                    DefectService.Outcome o = defects.transition(inv.userId(), acting, d.id(), opt(in, "to"),
                            new DefectService.TransitionInput(opt(in, "comment"), uuid(opt(in, "assignee")), opt(in, "fixCommit"),
                                    uuid(opt(in, "executionId"))), inv.sessionId(), inv.jobId());
                    yield Result.platform(o.pendingOwner() ? d.defectKey() + " stays " + o.status()
                            + "; the request is waiting for the Owner's decision." : d.defectKey() + " is now " + o.status() + ".");
                }
                default -> Result.error("Unknown tool " + inv.toolKey());
            };
        } catch (AisepException e) {
            return Result.error("Not done: " + e.getMessage());
        }
    }

    private Result read(Invocation inv, JsonNode in) {
        if ("defect".equals(in.path("part").asString(""))) {
            DefectRow d = defects.byKey(inv.projectId(), in.path("key").asString(""));
            StringBuilder sb = new StringBuilder(json.writeValueAsString(d)).append("\nLinks:\n");
            defects.links(d.id()).forEach(l -> sb.append(l.linkType()).append(' ').append(l.target()).append(' ')
                    .append(l.label()).append('\n'));
            sb.append("History:\n");
            defects.history(d.id()).forEach(t -> sb.append(t.at()).append(' ').append(t.fromStatus()).append(" → ")
                    .append(t.toStatus()).append(" by ").append(t.actorKind()).append(t.agentRole() == null ? "" : " " + t.agentRole())
                    .append(": ").append(t.comment()).append('\n'));
            return Result.data(sb.toString(), "defect", d.defectKey(), Set.of(ContentScope.REQ_DOCS));
        }
        List<String> statuses = new ArrayList<>();
        in.path("status").forEach(s -> statuses.add(s.asString()));
        Filter f = new Filter(statuses.isEmpty() ? null : statuses, null,
                in.path("assignedToMe").asBoolean(false) ? inv.userId() : null, null);
        StringBuilder sb = new StringBuilder();
        for (JdbcDefectStore.DefectRow d : defects.list(inv.projectId(), f)) {
            sb.append(d.defectKey()).append(" [").append(d.severity()).append(", ").append(d.status()).append("] ")
                    .append(d.title()).append(d.fixCommit() == null ? "" : " (fix " + d.fixCommit() + ")").append('\n');
        }
        return Result.data(sb.isEmpty() ? "No defects." : sb.toString(), "defects", "list", Set.of(ContentScope.REQ_DOCS));
    }
}
