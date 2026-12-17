package com.aisep.agent.application;

import com.aisep.access.api.Operation;
import com.aisep.ai.api.AgentRole;
import java.util.Map;

/** The operation that starting or continuing a session of each role requires (BR-06, SRS 4.3). */
public final class AgentRoles {

    private AgentRoles() {}

    public static Operation runOperation(AgentRole role) {
        return com.aisep.agent.api.AgentRoleOperations.runOperation(role);
    }

    public static String jobType(AgentRole role) {
        return "agent.session." + role.name();
    }
}
