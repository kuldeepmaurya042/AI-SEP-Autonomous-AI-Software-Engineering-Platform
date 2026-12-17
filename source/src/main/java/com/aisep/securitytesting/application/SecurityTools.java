package com.aisep.securitytesting.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.securitytesting.domain.ThreatModel;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.FindingRow;
import com.aisep.shared.AisepException;
import com.aisep.shared.Errors;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security Tester tools (SDD 6.4). Scans and scopes are checked by {@link ScanService} and
 * {@link ScopeService}; an agent can propose a scope but never confirm one, and every scan stays
 * inside the confirmed scope.
 */
@Component
class SecurityTools implements ToolProvider {

    private final ScopeService scopes;
    private final ScanService scans;
    private final SonarQubeImport sonar;
    private final FindingService findings;
    private final ThreatModelService threats;
    private final JdbcSecurityStore store;
    private final JsonMapper json;

    SecurityTools(ScopeService scopes, ScanService scans, SonarQubeImport sonar, FindingService findings,
            ThreatModelService threats, JdbcSecurityStore store, JsonMapper json) {
        this.scopes = scopes;
        this.scans = scans;
        this.sonar = sonar;
        this.findings = findings;
        this.threats = threats;
        this.store = store;
        this.json = json;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("read_security", "Reads security testing state: part 'scope' (confirmed and draft scopes), 'findings' "
                        + "(optionally by status), 'finding' with a key, 'scans', or 'threat_model'.", """
                        {"type":"object","properties":{"part":{"type":"string","enum":["scope","findings","finding","scans",
                         "threat_model"]},"key":{"type":"string"},"status":{"type":"array","items":{"type":"string"}}},
                         "required":["part"]}""", Operation.SECURITY_READ, Set.of(ContentScope.SOURCE_CODE)),
                new Tool("propose_security_scope", "Proposes a security test scope for a person holding Security Tester to "
                        + "confirm. Targets are the project's own sandbox targets: TEST_ENVIRONMENT (a test-environment asset "
                        + "path), SOURCE, IMAGE (a registered image name) or SONARQUBE_PROJECT (a project key).", """
                        {"type":"object","properties":{"targets":{"type":"array","items":{"type":"object","properties":{
                           "type":{"type":"string","enum":["TEST_ENVIRONMENT","SOURCE","IMAGE","SONARQUBE_PROJECT"]},
                           "ref":{"type":"string"}},"required":["type"]}},
                         "tools":{"type":"array","items":{"type":"string","enum":["ZAP_BASELINE","ZAP_ACTIVE","TRIVY_FS",
                           "TRIVY_CONFIG","TRIVY_SECRET","TRIVY_IMAGE","DEPENDENCY_CHECK","SONARQUBE"]}},
                         "windowStart":{"type":"string","description":"ISO-8601 instant"},
                         "windowEnd":{"type":"string","description":"ISO-8601 instant"},
                         "authorizationStatement":{"type":"string"}},
                         "required":["targets","tools","windowStart","windowEnd","authorizationStatement"]}""",
                        Operation.SCAN_SANDBOX_TARGET, Set.of()),
                new Tool("submit_threat_model", "Saves a new version of the STRIDE threat model: components, each with threats "
                        + "(category, threat, mitigation, status OPEN|PLANNED|MITIGATED|ACCEPTED, requirementKeys).", """
                        {"type":"object","properties":{"changeNote":{"type":"string"},"components":{"type":"array","items":{
                          "type":"object","properties":{"name":{"type":"string"},"description":{"type":"string"},
                          "trustBoundaries":{"type":"array","items":{"type":"string"}},
                          "threats":{"type":"array","items":{"type":"object","properties":{
                            "category":{"type":"string","enum":["SPOOFING","TAMPERING","REPUDIATION","INFORMATION_DISCLOSURE",
                              "DENIAL_OF_SERVICE","ELEVATION_OF_PRIVILEGE"]},
                            "threat":{"type":"string"},"mitigation":{"type":"string"},
                            "status":{"type":"string","enum":["OPEN","PLANNED","MITIGATED","ACCEPTED"]},
                            "requirementKeys":{"type":"array","items":{"type":"string"}},
                            "findingKeys":{"type":"array","items":{"type":"string"}}},
                            "required":["category","threat","status"]}}},"required":["name","threats"]}}},
                         "required":["components"]}""", Operation.THREAT_MODEL, Set.of()),
                new Tool("run_scan", "Runs a scanner from the confirmed scope against one of its targets; findings come from "
                        + "the tool's report.", """
                        {"type":"object","properties":{"tool":{"type":"string","enum":["ZAP_BASELINE","ZAP_ACTIVE","TRIVY_FS",
                          "TRIVY_CONFIG","TRIVY_SECRET","TRIVY_IMAGE","DEPENDENCY_CHECK","SONARQUBE"]},
                         "target":{"type":"string","description":"The target's ref from the scope; optional when only one fits"}},
                         "required":["tool"]}""", Operation.SCAN_SANDBOX_TARGET, Set.of()),
                new Tool("submit_review_finding", "Records a security review finding (stays AI-REVIEW until confirmed with "
                        + "evidence), or confirms one with 'confirm' and evidence (a tool finding key, a runId or an executionId).",
                        """
                        {"type":"object","properties":{"category":{"type":"string","enum":["AUTHENTICATION","AUTHORIZATION",
                          "IDOR","INJECTION","SSRF","SECRETS","OTHER"]},"title":{"type":"string"},"description":{"type":"string"},
                         "severity":{"type":"string","enum":["CRITICAL","HIGH","MEDIUM","LOW","INFORMATIONAL"]},
                         "cwe":{"type":"integer"},"file":{"type":"string"},"line":{"type":"integer"},
                         "confirm":{"type":"string","description":"Key of the review finding to confirm"},
                         "toolFinding":{"type":"string"},"runId":{"type":"string"},"executionId":{"type":"string"}}}""",
                        Operation.SECURITY_REVIEW, Set.of()),
                new Tool("update_finding", "Moves a finding along its lifecycle ('to', with comment, fixCommit, scanId, runId or "
                        + "executionId as the transition needs), or raises a defect for it with raiseDefect=true.", """
                        {"type":"object","properties":{"key":{"type":"string"},
                         "to":{"type":"string","enum":["ASSIGNED","IN_PROGRESS","FIXED","CLOSED","REOPENED","REJECTED",
                           "DEFERRED","ACCEPTED_RISK"]},
                         "comment":{"type":"string"},"assignee":{"type":"string"},"fixCommit":{"type":"string"},
                         "scanId":{"type":"string"},"runId":{"type":"string"},"executionId":{"type":"string"},
                         "raiseDefect":{"type":"boolean"}},"required":["key"]}""", Operation.SECURITY_READ, Set.of()));
    }

    private static @Nullable String opt(JsonNode n, String field) {
        return n.path(field).isString() && !n.path(field).asString().isBlank() ? n.path(field).asString().strip() : null;
    }

    private static @Nullable UUID uuid(@Nullable String s) {
        if (s == null) {
            return null;
        }
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_ID", s + " is not an ID.");
        }
    }

    private static @Nullable Instant instant(@Nullable String s) {
        try {
            return s == null ? null : Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw new Errors.BadRequest("INVALID_TIME", s + " is not an ISO-8601 instant.");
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
        if (!"SECURITY_TESTER".equals(inv.role()) && !"read_security".equals(inv.toolKey())) {
            return Result.error("Only the Security Tester agent uses " + inv.toolKey() + ".");
        }
        FindingService.Actor actor = new FindingService.Actor(inv.userId(), inv.role(), inv.sessionId(), inv.jobId());
        try {
            return switch (inv.toolKey()) {
                case "read_security" -> read(inv, in);
                case "propose_security_scope" -> {
                    List<ScopeService.TargetInput> targets = new ArrayList<>();
                    in.path("targets").forEach(t -> targets.add(new ScopeService.TargetInput(t.path("type").asString(""),
                            t.path("ref").asString(""), null, null)));
                    List<String> tools = new ArrayList<>();
                    in.path("tools").forEach(t -> tools.add(t.asString()));
                    ScopeService.ScopeView v = scopes.propose(inv.userId(), inv.projectId(), new ScopeService.ScopeInput(targets,
                            tools, instant(opt(in, "windowStart")), instant(opt(in, "windowEnd")),
                            opt(in, "authorizationStatement")), inv.sessionId());
                    yield Result.platform("Scope v" + v.version() + " proposed. A person holding Security Tester must confirm it "
                            + "before any scan runs.");
                }
                case "submit_threat_model" -> {
                    ThreatModel model;
                    try {
                        model = new ThreatModel(List.of(json.treeToValue(in.path("components"),
                                ThreatModel.Component[].class)));
                    } catch (RuntimeException e) {
                        yield Result.error("Not done: the threat model does not match the tool's schema.");
                    }
                    var saved = threats.submit(inv.userId(), inv.projectId(), model, opt(in, "changeNote"), inv.sessionId());
                    yield Result.platform("Threat model v" + saved.versionNo() + " saved.");
                }
                case "run_scan" -> {
                    String tool = in.path("tool").asString("");
                    if ("SONARQUBE".equals(tool)) {
                        yield Result.platform(sonar.importIssues(inv.userId(), inv.role(), inv.projectId(), opt(in, "target"),
                                inv.sessionId()).message());
                    }
                    ScanService.ScanStarted s = scans.startSandboxScan(inv.userId(), inv.role(), inv.projectId(), tool,
                            opt(in, "target"), inv.sessionId(), inv.jobId(), "tool:" + inv.sessionId() + ":" + UUID.randomUUID());
                    yield s.jobId() == null ? Result.platform(s.message()) : Result.started(s.jobId(), s.message());
                }
                case "submit_review_finding" -> {
                    if (opt(in, "confirm") != null) {
                        FindingRow f = findings.byKey(inv.projectId(), opt(in, "confirm"));
                        f = findings.confirm(actor, f.id(), opt(in, "toolFinding"), uuid(opt(in, "runId")),
                                uuid(opt(in, "executionId")), null);
                        yield Result.platform(f.findingKey() + " is confirmed.");
                    }
                    FindingRow f = findings.submitReview(actor, inv.projectId(), in.path("category").asString(""),
                            in.path("title").asString(""), in.path("description").asString(""), in.path("severity").asString(""),
                            in.path("cwe").isInt() ? in.path("cwe").asInt() : null, opt(in, "file"),
                            in.path("line").isInt() ? in.path("line").asInt() : null);
                    yield Result.platform(f.findingKey() + " recorded as AI-REVIEW; confirm it with evidence before it counts.");
                }
                case "update_finding" -> {
                    FindingRow f = findings.byKey(inv.projectId(), in.path("key").asString(""));
                    if (in.path("raiseDefect").asBoolean(false)) {
                        yield Result.platform("Raised " + findings.raiseDefect(actor, f.id()) + " for " + f.findingKey() + ".");
                    }
                    if (opt(in, "to") == null) {
                        yield Result.error("Give 'to' or raiseDefect.");
                    }
                    FindingService.Outcome o = findings.transition(actor, f.id(), opt(in, "to"), new FindingService.TransitionInput(
                            opt(in, "comment"), uuid(opt(in, "assignee")), opt(in, "fixCommit"), uuid(opt(in, "scanId")),
                            uuid(opt(in, "runId")), uuid(opt(in, "executionId"))));
                    yield Result.platform(o.pendingOwner() ? f.findingKey() + " stays " + o.status() + "; the request waits for "
                            + "the Owner." : f.findingKey() + " is now " + o.status() + ".");
                }
                default -> Result.error("Unknown tool " + inv.toolKey());
            };
        } catch (AisepException e) {
            return Result.error("Not done: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error("Not done: the input does not match the tool's schema.");
        }
    }

    @Override
    public Result childFinished(Invocation inv, UUID childJobId, String status, @Nullable String resultJson) {
        return store.scanByJob(childJobId).map(s -> {
            JdbcSecurityStore.ScanRow scan = store.scan(s.id()).orElseThrow();
            return Result.data(scan.tool() + " on " + scan.targetLabel() + ": " + scan.status() + " " + (scan.summaryJson() == null
                    ? "(no summary; the run job ended " + status + ")" : scan.summaryJson()), "scan", scan.id().toString(),
                    Set.of(ContentScope.SOURCE_CODE));
        }).orElse(Result.error("The scan job ended with status " + status + " and left no scan."));
    }

    private Result read(Invocation inv, JsonNode in) {
        StringBuilder sb = new StringBuilder();
        switch (in.path("part").asString("")) {
            case "scope" -> scopes.scopes(inv.projectId()).stream().limit(3).forEach(v -> sb.append(json.writeValueAsString(v))
                    .append('\n'));
            case "findings" -> {
                List<String> statuses = new ArrayList<>();
                in.path("status").forEach(s -> statuses.add(s.asString()));
                findings.list(inv.projectId(), new JdbcSecurityStore.Filter(statuses.isEmpty() ? null : statuses, null, null, null,
                        null)).forEach(f -> sb.append(f.findingKey()).append(" [").append(f.severity()).append(", ")
                        .append(f.status()).append(", ").append(f.confirmation()).append(", ").append(f.tool()).append("] ")
                        .append(f.title()).append('\n'));
            }
            case "finding" -> {
                FindingRow f = findings.byKey(inv.projectId(), in.path("key").asString(""));
                sb.append(json.writeValueAsString(f)).append("\nHistory:\n");
                findings.history(f.id()).forEach(h -> sb.append(h.at()).append(' ').append(h.fromStatus()).append(" → ")
                        .append(h.toStatus()).append(" by ").append(h.actorKind()).append(": ").append(h.comment()).append('\n'));
            }
            case "scans" -> store.scans(inv.projectId()).stream().limit(20).forEach(s -> sb.append(s.id()).append(' ')
                    .append(s.tool()).append(" on ").append(s.targetLabel()).append(": ").append(s.status()).append(' ')
                    .append(s.summaryJson() == null ? "" : s.summaryJson()).append('\n'));
            case "threat_model" -> threats.latest(inv.projectId()).ifPresentOrElse(m -> sb.append("v").append(m.versionNo())
                    .append(' ').append(m.modelJson()), () -> sb.append("No threat model yet."));
            default -> {
                return Result.error("Unknown part.");
            }
        }
        return Result.data(sb.isEmpty() ? "Nothing yet." : sb.toString(), "security", in.path("part").asString(""),
                Set.of(ContentScope.SOURCE_CODE));
    }
}
