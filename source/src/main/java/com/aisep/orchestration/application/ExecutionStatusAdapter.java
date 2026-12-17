package com.aisep.orchestration.application;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.orchestration.api.ExecutionStatus;
import com.aisep.orchestration.infrastructure.JdbcOrchestrationStore;
import com.aisep.project.api.Stage;

/** {@link ExecutionStatus} over the orchestration store. */
@Component
class ExecutionStatusAdapter implements ExecutionStatus {

    private final JdbcOrchestrationStore store;
    private final ExecutionEngine engine;

    ExecutionStatusAdapter(JdbcOrchestrationStore store, ExecutionEngine engine) {
        this.store = store;
        this.engine = engine;
    }

    @Override
    @Transactional(readOnly = true)
    public Status status(UUID projectId) {
        Map<String, String> stages = new LinkedHashMap<>();
        Map<String, @Nullable String> reasons = new LinkedHashMap<>();
        store.stages(projectId).forEach(s -> {
            stages.put(s.stage(), s.status());
            reasons.put(s.stage(), s.reason());
        });
        return new Status(store.state(projectId).map(JdbcOrchestrationStore.StateRow::status).orElse("NOT_STARTED"), stages,
                reasons, store.tasks(projectId).stream().map(t -> new Task(t.taskKey(), t.title(), t.stage(), t.kind(), t.status()))
                        .toList());
    }

    @Override
    public String stageHash(UUID projectId, Stage stage) {
        return engine.stageHash(projectId, stage);
    }
}
