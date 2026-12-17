package com.aisep.securitytesting.application;

import com.aisep.securitytesting.domain.ScanTool;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.FindingRow;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.Filter;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Security Assessment Report (FR-SCN-008): built only from recorded scans, findings and their
 * evidence. Tools in scope that never ran, or ran without a report, are listed as not run; AI review
 * findings without confirmation are listed apart and not counted as confirmed. The document module
 * (M15) renders it into the project's document set.
 */
@Service
public class SecurityReportService {

    private final JdbcSecurityStore store;
    private final ScopeService scopes;
    private final ThreatModelService threats;
    private final JsonMapper json;
    private final Clock clock;

    SecurityReportService(JdbcSecurityStore store, ScopeService scopes, ThreatModelService threats, JsonMapper json, Clock clock) {
        this.store = store;
        this.scopes = scopes;
        this.threats = threats;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> report(UUID projectId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", clock.instant().toString());
        out.put("basis", "Recorded scans, their tool reports and the findings normalized from them; nothing is inferred.");
        var scope = scopes.confirmed(projectId);
        out.put("scope", scope.map(scopes::view).orElse(null));
        List<ScanRow> scans = store.scans(projectId);
        List<Map<String, Object>> toolRows = new ArrayList<>();
        Set<String> inScope = scope.map(s -> scopes.tools(s).stream().map(Enum::name).collect(Collectors.toSet())).orElse(Set.of());
        for (ScanTool tool : ScanTool.values()) {
            List<ScanRow> forTool = scans.stream().filter(s -> s.tool().equals(tool.name())).toList();
            ScanRow ingested = forTool.stream().filter(s -> "INGESTED".equals(s.status())).findFirst().orElse(null);
            ScanRow latest = forTool.isEmpty() ? null : forTool.get(0);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tool", tool.name());
            row.put("inScope", inScope.contains(tool.name()));
            if (ingested != null) {
                row.put("status", "RAN");
                row.put("lastRun", ingested.ingestedAt() == null ? null : ingested.ingestedAt().toString());
                row.put("target", ingested.targetLabel());
                JsonNode summary = ingested.summaryJson() == null ? json.createObjectNode() : json.readTree(ingested.summaryJson());
                row.put("findings", summary.path("findings").asInt(0));
                row.put("notes", summary.path("notes"));
            } else {
                row.put("status", "NOT_RUN");
                row.put("reason", latest == null ? (inScope.contains(tool.name()) ? "No scan was run." : "Not in the confirmed scope.")
                        : latest.summaryJson() == null ? "The scan has not finished."
                                : json.readTree(latest.summaryJson()).path("reason").asString("The tool wrote no report."));
            }
            toolRows.add(row);
        }
        out.put("tools", toolRows);
        List<FindingRow> all = store.findings(projectId, new Filter(null, null, null, null, null));
        Set<String> open = EnumSet.copyOf(com.aisep.defects.domain.IssueStatus.OPEN).stream().map(Enum::name).collect(Collectors.toSet());
        Map<String, Map<String, Long>> bySeverity = new LinkedHashMap<>();
        for (String sev : List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFORMATIONAL")) {
            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("open", all.stream().filter(f -> f.severity().equals(sev) && open.contains(f.status())
                    && !"AI_REVIEW".equals(f.confirmation())).count());
            counts.put("closed", all.stream().filter(f -> f.severity().equals(sev) && "CLOSED".equals(f.status())).count());
            counts.put("acceptedOrDeferred", all.stream().filter(f -> f.severity().equals(sev)
                    && List.of("ACCEPTED_RISK", "DEFERRED").contains(f.status())).count());
            bySeverity.put(sev, counts);
        }
        out.put("confirmedFindingsBySeverity", bySeverity);
        out.put("findings", all.stream().filter(f -> !"AI_REVIEW".equals(f.confirmation())).map(this::row).toList());
        out.put("unconfirmedReviewFindings", all.stream().filter(f -> "AI_REVIEW".equals(f.confirmation())).map(this::row).toList());
        out.put("threatModel", threats.latest(projectId).map(m -> Map.of("version", m.versionNo(), "model",
                json.readTree(m.modelJson()))).orElse(null));
        out.put("blockingRelease", all.stream().filter(f -> open.contains(f.status()) && !"AI_REVIEW".equals(f.confirmation())
                && List.of("CRITICAL", "HIGH").contains(f.severity())).map(FindingRow::findingKey).toList());
        return out;
    }

    private Map<String, Object> row(FindingRow f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", f.findingKey());
        m.put("title", f.title());
        m.put("severity", f.severity());
        m.put("status", f.status());
        m.put("tool", f.tool());
        m.put("rule", f.ruleId());
        m.put("cwe", f.cwe());
        m.put("confirmation", f.confirmation());
        m.put("location", json.readTree(f.locationJson()));
        m.put("evidence", json.readTree(f.evidenceJson()));
        return m;
    }

    /** The report as Markdown, for download and for the document module. */
    @Transactional(readOnly = true)
    public String markdown(UUID projectId, String projectName) {
        Map<String, Object> r = report(projectId);
        StringBuilder sb = new StringBuilder("# Security Assessment Report — ").append(projectName).append("\n\n");
        sb.append("Generated ").append(r.get("generatedAt")).append(". ").append(r.get("basis")).append("\n\n## Scope\n\n");
        Object scope = r.get("scope");
        if (scope instanceof ScopeService.ScopeView s) {
            sb.append("Version ").append(s.version()).append(", confirmed ").append(s.confirmedAt()).append("; window ")
                    .append(s.windowStart()).append(" – ").append(s.windowEnd()).append(".\n\nAuthorization: ")
                    .append(s.authorizationStatement()).append("\n\nTargets:\n");
            s.targets().forEach(t -> sb.append("- ").append(t.get("label")).append('\n'));
        } else {
            sb.append("No confirmed scope.\n");
        }
        sb.append("\n## Tools\n\n| Tool | In scope | Status | Detail |\n| --- | --- | --- | --- |\n");
        for (Object o : (List<?>) r.get("tools")) {
            Map<?, ?> t = (Map<?, ?>) o;
            sb.append("| ").append(t.get("tool")).append(" | ").append(Boolean.TRUE.equals(t.get("inScope")) ? "yes" : "no").append(" | ")
                    .append("RAN".equals(t.get("status")) ? "ran" : "not run").append(" | ")
                    .append("RAN".equals(t.get("status")) ? t.get("findings") + " findings on " + t.get("target")
                            : String.valueOf(t.get("reason")).replace("|", "\\|")).append(" |\n");
        }
        sb.append("\n## Confirmed findings\n\n");
        appendFindings(sb, (List<?>) r.get("findings"));
        sb.append("\n## AI review findings awaiting confirmation (not counted as confirmed)\n\n");
        appendFindings(sb, (List<?>) r.get("unconfirmedReviewFindings"));
        List<?> blocking = (List<?>) r.get("blockingRelease");
        sb.append("\n## Release\n\n").append(blocking.isEmpty() ? "No open confirmed Critical or High findings."
                : "Open confirmed Critical or High findings block the release (BR-41): " + blocking + ".").append('\n');
        return sb.toString();
    }

    private static void appendFindings(StringBuilder sb, List<?> rows) {
        if (rows.isEmpty()) {
            sb.append("None.\n");
            return;
        }
        sb.append("| Key | Severity | Status | Tool | CWE | Title |\n| --- | --- | --- | --- | --- | --- |\n");
        for (Object o : rows) {
            Map<?, ?> f = (Map<?, ?>) o;
            sb.append("| ").append(f.get("key")).append(" | ").append(f.get("severity")).append(" | ").append(f.get("status"))
                    .append(" | ").append(f.get("tool")).append(" | ").append(f.get("cwe") == null ? "" : "CWE-" + f.get("cwe"))
                    .append(" | ").append(String.valueOf(f.get("title")).replace("|", "\\|")).append(" |\n");
        }
    }
}
