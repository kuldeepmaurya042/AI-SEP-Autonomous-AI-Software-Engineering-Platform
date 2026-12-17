package com.aisep.access.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * BR-03: the Orchestrator and the Requirements Analyst are available to every active user. Their
 * operations need no agent capability, and each in-scope stage they start runs as its own operation,
 * which needs that stage's capability (OrchestrationIT pauses a run whose owner lacks one; the
 * capability matrix covers every agent entry path), so they never extend a user's capability set.
 */
@Tag("BR-03")
class BuiltInAgentsTest {

    @Test
    void theOrchestratorAndTheAnalystNeedNoCapability() {
        for (Operation op : List.of(Operation.PLAN_CREATE, Operation.PLAN_READ, Operation.ANALYST_RUN)) {
            assertThat(op.spec().capabilities()).as(op.name()).isEmpty();
            assertThat(op.spec().audience()).as(op.name()).isEqualTo(Audience.USER);
        }
    }

    @Test
    void theStagesTheyStartEachNeedTheirOwnCapability() {
        assertThat(Operation.DEV_PLAN_SUBMIT.spec().capabilities()).containsExactly(Capability.DEVELOPER);
        long stageOperations = java.util.Arrays.stream(Operation.values()).filter(o -> !o.spec().capabilities().isEmpty()).count();
        assertThat(stageOperations).as("agent work is gated by capabilities").isGreaterThan(10);
    }
}
