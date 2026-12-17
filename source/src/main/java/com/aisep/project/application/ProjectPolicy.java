package com.aisep.project.application;

import com.aisep.access.api.Operation;
import com.aisep.access.api.ProjectRole;
import com.aisep.access.spi.ProjectAccessPolicy;
import com.aisep.project.domain.OperationStates;
import com.aisep.project.infrastructure.JdbcProjectStore;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Membership and workflow-state answers for the access decision (SRS 4.4 steps 4 and 7). */
@Component
class ProjectPolicy implements ProjectAccessPolicy {

    private final JdbcProjectStore store;

    ProjectPolicy(JdbcProjectStore store) {
        this.store = store;
    }

    @Override
    public boolean exists(UUID projectId) {
        return store.find(projectId).isPresent();
    }

    @Override
    public Optional<ProjectRole> memberRole(UUID projectId, UUID userId) {
        return store.roleOf(projectId, userId);
    }

    @Override
    public boolean stateAllows(UUID projectId, Operation operation) {
        return store.find(projectId).map(p -> OperationStates.allows(operation, p.state())).orElse(false);
    }

    @Override
    public Optional<java.util.function.Predicate<Operation>> stateSnapshot(UUID projectId) {
        return store.find(projectId).map(p -> op -> OperationStates.allows(op, p.state()));
    }
}
