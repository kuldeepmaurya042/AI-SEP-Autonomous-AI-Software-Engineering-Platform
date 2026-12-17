package com.aisep.testing.application;

import com.aisep.requirements.api.BaselineQuery;
import com.aisep.testing.domain.TestCategory;
import com.aisep.testing.infrastructure.JdbcTestStore;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import com.aisep.testing.infrastructure.JdbcTestStore.ExecutionRow;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Requirement coverage (FR-TST-012) and test reports (FR-TST-013), computed only from stored cases
 * and executions. AI heuristic reviews are listed apart and never count as a pass or a fail
 * (ISS-11); manual and automated results keep their labels.
 */
@Service
public class CoverageService {

    public record CaseStatus(String key, String title, String category, String executionMode, @Nullable String latestStatus,
            @Nullable String latestLabel, @Nullable Instant latestAt, @Nullable String environment) {}

    public record RequirementCoverage(String key, String type, String text, String status, List<CaseStatus> cases) {}

    public record Coverage(@Nullable Integer baselineNo, int requirements, int covered, int passing,
            List<RequirementCoverage> rows) {}

    private final JdbcTestStore store;
    private final BaselineQuery baselines;
    private final JsonMapper json;
    private final Clock clock;

    CoverageService(JdbcTestStore store, BaselineQuery baselines, JsonMapper json, Clock clock) {
        this.store = store;
        this.baselines = baselines;
        this.json = json;
        this.clock = clock;
    }

    /** Latest status per case and environment; an environment-less result covers every environment. */
    private Map<UUID, List<ExecutionRow>> latestByCase(UUID projectId) {
        Map<UUID, Map<String, ExecutionRow>> latest = new HashMap<>();
        List<ExecutionRow> all = store.projectExecutions(projectId);
        Set<UUID> corrected = corrected(all);
        for (ExecutionRow e : all) {
            if ("AI-HEURISTIC".equals(e.label()) || corrected.contains(e.id())) {
                continue;
            }
            latest.computeIfAbsent(e.caseId(), k -> new LinkedHashMap<>()).putIfAbsent(e.environment(), e);
        }
        Map<UUID, List<ExecutionRow>> out = new HashMap<>();
        latest.forEach((k, v) -> out.put(k, new ArrayList<>(v.values())));
        return out;
    }

    /** Results replaced by a correction (DATA-10): kept as records, never counted. */
    private static Set<UUID> corrected(List<ExecutionRow> all) {
        Set<UUID> out = new java.util.HashSet<>();
        for (ExecutionRow e : all) {
            if (e.corrects() != null) {
                out.add(e.corrects());
            }
        }
        return out;
    }

    static String combine(List<String> statuses) {
        if (statuses.isEmpty()) {
            return "NOT_RUN";
        }
        if (statuses.contains("FAIL")) {
            return "FAIL";
        }
        if (statuses.contains("BLOCKED")) {
            return "BLOCKED";
        }
        if (statuses.stream().allMatch("PASS"::equals)) {
            return "PASS";
        }
        return statuses.contains("PASS") ? "PARTIAL" : "NOT_RUN";
    }

    @Transactional(readOnly = true)
    public Coverage coverage(UUID projectId) {
        BaselineQuery.ApprovedBaseline b = baselines.approved(projectId).orElse(null);
        if (b == null) {
            return new Coverage(null, 0, 0, 0, List.of());
        }
        List<CurrentCase> cases = store.currentCases(projectId).stream().filter(c -> "ACTIVE".equals(c.testCase().status())).toList();
        Map<UUID, List<ExecutionRow>> latest = latestByCase(projectId);
        List<RequirementCoverage> rows = new ArrayList<>();
        int covered = 0;
        int passing = 0;
        for (BaselineQuery.BaselineRequirement r : b.requirements()) {
            List<CaseStatus> linked = new ArrayList<>();
            List<String> statuses = new ArrayList<>();
            for (CurrentCase c : cases) {
                List<String> keys = List.of(json.readValue(c.version().requirementKeysJson(), String[].class));
                if (!keys.contains(r.key())) {
                    continue;
                }
                List<ExecutionRow> results = latest.getOrDefault(c.testCase().id(), List.of());
                String caseStatus = results.isEmpty() ? null : combine(results.stream().map(ExecutionRow::status).toList());
                ExecutionRow newest = results.stream().max(java.util.Comparator.comparing(ExecutionRow::executedAt)).orElse(null);
                linked.add(new CaseStatus(c.testCase().caseKey(), c.version().title(), c.version().category(),
                        c.version().executionMode(), caseStatus, newest == null ? null : newest.label(),
                        newest == null ? null : newest.executedAt(),
                        results.size() > 1 ? results.size() + " environments" : newest == null ? null : newest.environment()));
                statuses.add(caseStatus == null ? "NOT_RUN" : caseStatus);
            }
            String status = linked.isEmpty() ? "NO_CASES" : combine(statuses);
            if (!linked.isEmpty()) {
                covered++;
            }
            if ("PASS".equals(status)) {
                passing++;
            }
            rows.add(new RequirementCoverage(r.key(), r.type(), r.text(), status, linked));
        }
        return new Coverage(b.baselineNo(), b.requirements().size(), covered, passing, rows);
    }

    /**
     * The test report (FR-TST-013): functional and non-functional results, performance measurements
     * against their targets, manual and AI heuristic results apart — all from stored executions.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> report(UUID projectId) {
        List<CurrentCase> cases = store.currentCases(projectId);
        Map<UUID, CurrentCase> byId = new HashMap<>();
        cases.forEach(c -> byId.put(c.testCase().id(), c));
        Map<UUID, List<ExecutionRow>> latest = latestByCase(projectId);
        List<ExecutionRow> all = store.projectExecutions(projectId);
        Map<String, Integer> functional = new LinkedHashMap<>(Map.of("PASS", 0, "FAIL", 0, "BLOCKED", 0, "NOT_RUN", 0));
        Map<String, Integer> nonFunctional = new LinkedHashMap<>(Map.of("PASS", 0, "FAIL", 0, "BLOCKED", 0, "NOT_RUN", 0));
        Map<String, Integer> byLabel = new LinkedHashMap<>(Map.of("AUTOMATED", 0, "HUMAN-EXECUTED", 0, "AI-HEURISTIC", 0));
        List<Map<String, Object>> failing = new ArrayList<>();
        List<Map<String, Object>> performance = new ArrayList<>();
        List<Map<String, Object>> heuristic = new ArrayList<>();
        Set<UUID> corrected = corrected(all);
        for (ExecutionRow e : all) {
            if (!corrected.contains(e.id())) {
                byLabel.merge(e.label(), 1, Integer::sum);
            }
        }
        int notExecuted = 0;
        for (CurrentCase c : cases) {
            if (!"ACTIVE".equals(c.testCase().status())) {
                continue;
            }
            TestCategory category = TestCategory.valueOf(c.version().category());
            List<ExecutionRow> results = latest.getOrDefault(c.testCase().id(), List.of());
            if (results.isEmpty()) {
                notExecuted++;
            }
            for (ExecutionRow e : results) {
                (category.nonFunctional() ? nonFunctional : functional).merge(e.status(), 1, Integer::sum);
                if ("FAIL".equals(e.status()) || "BLOCKED".equals(e.status())) {
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("case", c.testCase().caseKey());
                    f.put("title", c.version().title());
                    f.put("status", e.status());
                    f.put("environment", e.environment());
                    f.put("label", e.label());
                    f.put("actual", e.actual().length() > 500 ? e.actual().substring(0, 500) + "…" : e.actual());
                    f.put("executedAt", e.executedAt());
                    failing.add(f);
                }
                if (e.nfrResult() != null) {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("case", c.testCase().caseKey());
                    p.put("title", c.version().title());
                    p.put("result", e.nfrResult());
                    p.put("target", c.version().nfrTargetJson() == null ? null : json.readTree(c.version().nfrTargetJson()));
                    JsonNode m = e.measurementsJson() == null ? null : json.readTree(e.measurementsJson());
                    p.put("measurements", m);
                    p.put("executedAt", e.executedAt());
                    performance.add(p);
                }
            }
        }
        for (ExecutionRow e : all) {
            if ("AI-HEURISTIC".equals(e.label())) {
                CurrentCase c = byId.get(e.caseId());
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("case", c == null ? null : c.testCase().caseKey());
                h.put("verdict", e.measurementsJson() == null ? null
                        : json.readTree(e.measurementsJson()).path("heuristicVerdict").asString(null));
                h.put("observations", e.actual());
                h.put("executedAt", e.executedAt());
                heuristic.add(h);
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", clock.instant());
        report.put("basis", "Computed from " + all.size() + " stored execution(s) of " + cases.size()
                + " test case(s); nothing in this report comes from model text.");
        report.put("functional", functional);
        report.put("nonFunctional", nonFunctional);
        report.put("byLabel", byLabel);
        report.put("casesNotExecuted", notExecuted);
        report.put("failingOrBlocked", failing);
        report.put("performance", performance);
        report.put("aiHeuristic", heuristic);
        report.put("coverage", coverage(projectId));
        return report;
    }
}
