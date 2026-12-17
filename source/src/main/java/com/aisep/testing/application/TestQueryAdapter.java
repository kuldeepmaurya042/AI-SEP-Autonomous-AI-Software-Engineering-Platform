package com.aisep.testing.application;

import com.aisep.testing.api.TestQuery;
import com.aisep.testing.infrastructure.JdbcTestStore;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** {@link TestQuery} over the testing store. */
@Component
class TestQueryAdapter implements TestQuery {

    private final JdbcTestStore store;
    private final JsonMapper json;

    TestQueryAdapter(JdbcTestStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    private CaseInfo info(CurrentCase c) {
        return new CaseInfo(c.testCase().id(), c.testCase().projectId(), c.testCase().caseKey(), c.version().title(),
                List.of(json.readValue(c.version().requirementKeysJson(), String[].class)),
                List.of(json.readValue(c.version().stepsJson(), String[].class)), c.version().expected(), c.version().environment());
    }

    @Override
    @Transactional(readOnly = true)
    public List<CaseResult> caseResults(UUID projectId) {
        java.util.Map<UUID, JdbcTestStore.ExecutionRow> latest = new java.util.HashMap<>();
        for (JdbcTestStore.ExecutionRow e : store.projectExecutions(projectId)) {
            if (!"AI-HEURISTIC".equals(e.label()) && !"DEVELOPER".equals(e.purpose())) {
                latest.merge(e.caseId(), e, (a, b) -> a.executedAt().isAfter(b.executedAt()) ? a : b);
            }
        }
        List<CaseResult> out = new java.util.ArrayList<>();
        for (CurrentCase c : store.currentCases(projectId)) {
            if (!"ACTIVE".equals(c.testCase().status())) {
                continue;
            }
            JdbcTestStore.ExecutionRow e = latest.get(c.testCase().id());
            out.add(new CaseResult(c.testCase().caseKey(), c.version().title(), c.version().category(),
                    com.aisep.testing.domain.TestCategory.valueOf(c.version().category()).nonFunctional(),
                    c.version().executionMode(), List.of(json.readValue(c.version().requirementKeysJson(), String[].class)),
                    e == null ? null : e.status(), e == null ? null : e.label(), e == null ? null : e.commitSha(),
                    e == null ? null : e.id(), e == null ? null : e.sandboxRunId(), e == null ? null : e.nfrResult()));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ExecutionInfo> execution(UUID executionId) {
        return store.execution(executionId).flatMap(e -> store.currentCase(e.caseId()).map(c -> new ExecutionInfo(e.id(),
                e.projectId(), e.caseId(), c.testCase().caseKey(), c.version().title(),
                List.of(json.readValue(c.version().requirementKeysJson(), String[].class)), e.status(), e.label(),
                e.environment(), e.purpose(), e.executedBy(), e.sandboxRunId(), e.commitSha(), e.actual(), e.executedAt())));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CaseInfo> testCase(UUID caseId) {
        return store.currentCase(caseId).map(this::info);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CaseInfo> caseByKey(UUID projectId, String key) {
        return store.currentCaseByKey(projectId, key).map(this::info);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ExecutionInfo> latestExecution(UUID projectId, String caseKey) {
        return store.currentCaseByKey(projectId, caseKey).flatMap(c -> store.executions(c.testCase().id()).stream()
                .max(java.util.Comparator.comparing(JdbcTestStore.ExecutionRow::executedAt))).flatMap(e -> execution(e.id()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExecutionInfo> executions(UUID projectId, String caseKey) {
        return store.currentCaseByKey(projectId, caseKey).map(c -> store.executions(c.testCase().id()).stream()
                .map(e -> execution(e.id()).orElseThrow()).toList()).orElse(List.of());
    }
}
