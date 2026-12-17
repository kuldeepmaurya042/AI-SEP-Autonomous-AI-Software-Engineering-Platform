package com.aisep.securitytesting.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.defects.domain.IssueStatus;
import com.aisep.documents.spi.DocumentSource;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.FindingRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import com.aisep.traceability.spi.TraceSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security testing records for generated documents and trace links: the confirmed scope, scans,
 * findings (AI review findings marked unconfirmed), the summary by severity and the threat model.
 */
@Component
class SecurityDocumentSource implements DocumentSource, TraceSource {

    private static final String NO_SCANS = "No security scan has been run.";
    private static final JdbcSecurityStore.Filter ALL = new JdbcSecurityStore.Filter(null, null, null, null, null);
    private static final List<String> FINDING_COLUMNS = List.of("Finding", "Title", "Severity", "Status", "Tool", "Rule", "CWE",
            "Confirmation", "Location");

    private final JdbcSecurityStore store;
    private final JsonMapper json;

    SecurityDocumentSource(JdbcSecurityStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    public Set<String> datasets() {
        return Set.of("security.scope", "security.scans", "security.summary", "security.findings", "security.open_findings",
                "security.threat_model");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dataset> dataset(UUID projectId, String name) {
        return Optional.ofNullable(switch (name) {
            case "security.scope" -> scope(projectId);
            case "security.scans" -> scans(projectId);
            case "security.summary" -> summary(projectId);
            case "security.findings" -> findings(projectId, "security.findings", "Security findings", false);
            case "security.open_findings" -> findings(projectId, "security.open_findings", "Open security findings", true);
            case "security.threat_model" -> threats(projectId);
            default -> null;
        });
    }

    private static String str(JsonNode n) {
        return n.isValueNode() ? n.asString("") : n.toString();
    }

    private Dataset scope(UUID projectId) {
        var s = store.confirmedScope(projectId);
        if (s.isEmpty()) {
            return Dataset.unavailable("security.scope", "Security test scope", "No security test scope has been confirmed.");
        }
        var row = s.get();
        List<List<String>> rows = new ArrayList<>();
        for (JsonNode t : json.readTree(row.targetsJson())) {
            rows.add(List.of(t.path("type").asString(""), t.path("ref").asString("")));
        }
        List<String> tools = new ArrayList<>();
        json.readTree(row.toolsJson()).forEach(t -> tools.add(str(t)));
        String text = "Scope version " + row.versionNo() + ", confirmed " + (row.confirmedAt() == null ? "" : row.confirmedAt())
                + ". Test window " + row.windowStart() + " to " + row.windowEnd() + ". Tools: " + String.join(", ", tools)
                + ". Authorization: " + row.authorizationStatement();
        return Dataset.of("security.scope", "Security test scope", List.of("Target type", "Target"), rows, text, List.of(),
                List.of("scope:v" + row.versionNo()));
    }

    private Dataset scans(UUID projectId) {
        List<ScanRow> scans = store.scans(projectId);
        if (scans.isEmpty()) {
            return Dataset.unavailable("security.scans", "Scans", NO_SCANS);
        }
        List<List<String>> rows = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (ScanRow s : scans) {
            JsonNode summary = s.summaryJson() == null ? json.createObjectNode() : json.readTree(s.summaryJson());
            rows.add(List.of(s.tool(), s.targetLabel(), s.status(), s.purpose(),
                    summary.has("findings") ? String.valueOf(summary.path("findings").asInt(0)) : "",
                    s.createdAt().toString(), s.ingestedAt() == null ? "" : s.ingestedAt().toString(),
                    s.sandboxRunId() == null ? "" : s.sandboxRunId().toString()));
            evidence.add("scan:" + s.id());
            if (s.sandboxRunId() != null) {
                evidence.add("run:" + s.sandboxRunId());
            }
        }
        return Dataset.table("security.scans", "Scans", List.of("Tool", "Target", "Status", "Purpose", "Findings", "Started",
                "Ingested", "Run"), rows, evidence);
    }

    private Dataset summary(UUID projectId) {
        List<FindingRow> all = store.findings(projectId, ALL);
        if (store.scans(projectId).isEmpty() && all.isEmpty()) {
            return Dataset.unavailable("security.summary", "Security summary", NO_SCANS);
        }
        Map<String, int[]> bySeverity = new LinkedHashMap<>();
        for (String sev : List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFORMATIONAL")) {
            bySeverity.put(sev, new int[3]);
        }
        int unconfirmed = 0;
        List<String> blocking = new ArrayList<>();
        for (FindingRow f : all) {
            if ("AI_REVIEW".equals(f.confirmation())) {
                unconfirmed++;
                continue;
            }
            int[] c = bySeverity.computeIfAbsent(f.severity(), k -> new int[3]);
            IssueStatus st = IssueStatus.valueOf(f.status());
            if (IssueStatus.OPEN.contains(st)) {
                c[0]++;
                if ("CRITICAL".equals(f.severity()) || "HIGH".equals(f.severity())) {
                    blocking.add(f.findingKey());
                }
            } else if (st == IssueStatus.CLOSED) {
                c[1]++;
            } else if (st == IssueStatus.ACCEPTED_RISK || st == IssueStatus.DEFERRED) {
                c[2]++;
            }
        }
        List<List<String>> rows = new ArrayList<>();
        bySeverity.forEach((s, c) -> rows.add(List.of(s, String.valueOf(c[0]), String.valueOf(c[1]), String.valueOf(c[2]))));
        String text = "Confirmed findings by severity. Unconfirmed AI review findings (not counted until confirmed with "
                + "evidence): " + unconfirmed + ". Open critical or high findings: "
                + (blocking.isEmpty() ? "none" : String.join(", ", blocking)) + ".";
        return Dataset.of("security.summary", "Security summary", List.of("Severity", "Open", "Closed", "Accepted or deferred"),
                rows, text, List.of(), List.of());
    }

    private Dataset findings(UUID projectId, String name, String title, boolean openOnly) {
        List<FindingRow> all = store.findings(projectId, ALL);
        if (store.scans(projectId).isEmpty() && all.isEmpty()) {
            return Dataset.unavailable(name, title, NO_SCANS);
        }
        List<List<String>> rows = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (FindingRow f : all) {
            if (openOnly && !IssueStatus.OPEN.contains(IssueStatus.valueOf(f.status()))) {
                continue;
            }
            rows.add(List.of(f.findingKey(), f.title(), f.severity(), f.status(), f.tool(), f.ruleId(),
                    f.cwe() == null ? "" : "CWE-" + f.cwe(), "AI_REVIEW".equals(f.confirmation()) ? "AI-REVIEW (unconfirmed)"
                            : f.confirmation(), location(f.locationJson())));
            evidence.add(f.findingKey());
        }
        return Dataset.table(name, title, FINDING_COLUMNS, rows, evidence);
    }

    private String location(String locationJson) {
        JsonNode n = json.readTree(locationJson);
        List<String> parts = new ArrayList<>();
        for (var e : n.properties()) {
            if (e.getValue().isValueNode() && !e.getValue().asString("").isBlank()) {
                parts.add(e.getKey() + "=" + e.getValue().asString(""));
            }
        }
        return String.join(" ", parts);
    }

    private Dataset threats(UUID projectId) {
        var model = store.latestThreatModel(projectId);
        if (model.isEmpty()) {
            return Dataset.unavailable("security.threat_model", "Threat model", "No threat model has been recorded.");
        }
        List<List<String>> rows = new ArrayList<>();
        for (JsonNode c : json.readTree(model.get().modelJson()).path("components")) {
            for (JsonNode t : c.path("threats")) {
                rows.add(List.of(c.path("name").asString(""), t.path("category").asString(""), t.path("threat").asString(""),
                        t.path("mitigation").asString(""), t.path("status").asString(""), joined(t.path("requirementKeys")),
                        joined(t.path("findingKeys"))));
            }
        }
        return Dataset.table("security.threat_model", "Threat model (STRIDE, version " + model.get().versionNo() + ")",
                List.of("Component", "Category", "Threat", "Mitigation", "Status", "Requirements", "Findings"), rows,
                List.of("threat-model:v" + model.get().versionNo()));
    }

    private static String joined(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString("")));
        return String.join(", ", out);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Link> links(UUID projectId) {
        List<Link> out = new ArrayList<>();
        Map<UUID, ScanRow> scans = new HashMap<>();
        store.scans(projectId).forEach(s -> scans.put(s.id(), s));
        for (FindingRow f : store.findings(projectId, ALL)) {
            if (f.fixCommit() != null) {
                out.add(new Link("FINDING", f.findingKey(), "COMMIT", f.fixCommit(), "FIXED_IN", "Fix commit"));
            }
            ScanRow origin = f.originScanId() == null ? null : scans.get(f.originScanId());
            if (origin != null && origin.sandboxRunId() != null) {
                out.add(new Link("FINDING", f.findingKey(), "RUN", origin.sandboxRunId().toString(), "FOUND_BY", origin.tool()));
            }
        }
        store.latestThreatModel(projectId).ifPresent(m -> {
            for (JsonNode c : json.readTree(m.modelJson()).path("components")) {
                for (JsonNode t : c.path("threats")) {
                    for (JsonNode finding : t.path("findingKeys")) {
                        for (JsonNode req : t.path("requirementKeys")) {
                            out.add(new Link("FINDING", finding.asString(""), "REQUIREMENT", req.asString(""), "THREATENS",
                                    t.path("threat").asString("")));
                        }
                    }
                }
            }
        });
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Node> nodes(UUID projectId) {
        return store.findings(projectId, ALL).stream().map(f -> new Node("FINDING", f.findingKey(), f.title(), f.status())).toList();
    }
}
