package com.aisep.agent.api;

import com.aisep.access.api.Operation;
import com.aisep.ai.api.AgentRole;
import java.util.Map;

/** The operation that starting or continuing a session of each role requires (BR-06, SRS 4.3). */
public final class AgentRoleOperations {

    private AgentRoleOperations() {}

    private static final Map<AgentRole, Operation> RUN = Map.of(
            AgentRole.ORCHESTRATOR, Operation.PLAN_CREATE,
            AgentRole.REQUIREMENTS_ANALYST, Operation.ANALYST_RUN,
            AgentRole.ARCHITECT, Operation.ARCHITECTURE_RUN,
            AgentRole.DEVELOPER, Operation.DEVELOPER_RUN,
            AgentRole.TESTER, Operation.TESTER_RUN,
            AgentRole.SECURITY_TESTER, Operation.SECURITY_TESTER_RUN,
            AgentRole.DOCUMENTATION, Operation.DOCUMENTATION_RUN);

    public static Operation runOperation(AgentRole role) {
        return RUN.get(role);
    }
}
