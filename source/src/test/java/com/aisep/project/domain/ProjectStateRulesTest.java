package com.aisep.project.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Operation;
import com.aisep.project.api.ProjectState;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class ProjectStateRulesTest {

    @Test
    @Tag("FR-PRJ-007")
    void everyProjectOperationHasAnExplicitStateRule() {
        Arrays.stream(Operation.values()).filter(op -> op.spec().projectScoped())
                .forEach(op -> assertThat(OperationStates.allowed(op)).as(op.name()).isPresent());
    }

    @Test
    @Tag("FR-PRJ-007") @Tag("FR-PRJ-011")
    void frozenBlocksAgentWorkAndArchivedIsReadOnly() {
        for (Operation op : Operation.values()) {
            if (!op.spec().projectScoped()) {
                continue;
            }
            boolean agentWork = !op.spec().capabilities().isEmpty() || op.spec().cloudScope() != null;
            if (agentWork) {
                assertThat(OperationStates.allows(op, ProjectState.FROZEN)).as(op + " in FROZEN").isFalse();
            }
            boolean read = op.name().endsWith("_READ") || op == Operation.BASELINE_EXPORT || op == Operation.PROJECT_EVENTS_STREAM;
            // Hard delete of an archived project needs its destructive authorization requested and approved there.
            boolean archiveOp = op == Operation.PROJECT_RESTORE || op == Operation.PROJECT_HARD_DELETE
                    || op == Operation.DESTRUCTIVE_REQUEST || op == Operation.DESTRUCTIVE_APPROVE;
            assertThat(OperationStates.allows(op, ProjectState.ARCHIVED)).as(op + " in ARCHIVED").isEqualTo(read || archiveOp);
        }
        assertThat(OperationStates.allows(Operation.CODE_WRITE, ProjectState.IN_PROGRESS)).isTrue();
        assertThat(OperationStates.allows(Operation.CODE_WRITE, ProjectState.BASELINED)).isFalse();
        assertThat(OperationStates.allows(Operation.REQUIREMENT_EDIT, ProjectState.BASELINED)).isFalse();
        assertThat(OperationStates.allows(Operation.ANALYST_RUN, ProjectState.DRAFT)).isTrue();
        assertThat(OperationStates.allows(Operation.CHECKPOINT_DECIDE, ProjectState.AWAITING_APPROVAL)).isTrue();
        assertThat(OperationStates.allows(Operation.CHECKPOINT_DECIDE, ProjectState.BASELINED)).as("change requests").isTrue();
        assertThat(OperationStates.allows(Operation.CHECKPOINT_DECIDE, ProjectState.DRAFT)).isFalse();
        assertThat(OperationStates.allows(Operation.OWNERSHIP_REASSIGN, ProjectState.FROZEN)).isTrue();
        assertThat(OperationStates.allows(Operation.DESTRUCTIVE_REQUEST, ProjectState.FROZEN)).isFalse();
    }

    @Test
    void lifecycleFollowsTheSrsTable() {
        assertThat(ProjectStateMachine.canMove(ProjectState.DRAFT, ProjectState.ANALYSIS)).isTrue();
        assertThat(ProjectStateMachine.canMove(ProjectState.DRAFT, ProjectState.IN_PROGRESS)).isFalse();
        assertThat(ProjectStateMachine.canMove(ProjectState.BASELINE_PENDING, ProjectState.BASELINED)).isTrue();
        assertThat(ProjectStateMachine.canMove(ProjectState.IN_PROGRESS, ProjectState.RELEASED)).isFalse();
        assertThat(ProjectStateMachine.canMove(ProjectState.READY_FOR_RELEASE, ProjectState.RELEASED)).isTrue();
        assertThat(ProjectStateMachine.canSuspend(ProjectState.IN_PROGRESS, ProjectState.FROZEN)).isTrue();
        assertThat(ProjectStateMachine.canSuspend(ProjectState.FROZEN, ProjectState.FROZEN)).isFalse();
        assertThat(ProjectStateMachine.canSuspend(ProjectState.FROZEN, ProjectState.ARCHIVED)).isTrue();
        assertThat(ProjectStateMachine.canSuspend(ProjectState.ARCHIVED, ProjectState.ARCHIVED)).isFalse();
        for (ProjectState s : ProjectState.values()) {
            assertThat(ProjectStateMachine.next(s)).doesNotContain(ProjectState.FROZEN, ProjectState.ARCHIVED);
        }
    }
}
