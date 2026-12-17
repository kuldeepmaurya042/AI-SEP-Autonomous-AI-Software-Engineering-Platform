package com.aisep.agent.application;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The check before every tool call (FR-AI-009, -010, SEC-41): the tool must be offered to the
 * session's role and registered, and the access decision for the tool's operation must allow the
 * session's requester now. The model cannot widen this: whatever it asks for, a refused call never
 * reaches the tool.
 */
@Component
class ToolGuard {

    record Decision(boolean allowed, String reason, ToolRegistry.@org.jspecify.annotations.Nullable Entry entry) {
        static Decision deny(String reason) {
            return new Decision(false, reason, null);
        }
    }

    private final ToolRegistry registry;
    private final AccessDecisions decisions;
    private final AuditRecorder audit;

    ToolGuard(ToolRegistry registry, AccessDecisions decisions, AuditRecorder audit) {
        this.registry = registry;
        this.decisions = decisions;
        this.audit = audit;
    }

    Decision check(UUID sessionId, UUID userId, UUID projectId, String role, List<String> offered, String toolKey) {
        if (!offered.contains(toolKey) || registry.find(toolKey).isEmpty()) {
            audit.recordIndependently(new AuditEvent(userId, AuditEvent.ActorType.AGENT, "AGENT_TOOL_REFUSED", projectId,
                    Map.of("sessionId", sessionId.toString(), "role", role, "tool", toolKey, "reason", "TOOL_NOT_OFFERED"),
                    AuditEvent.Outcome.DENIED));
            return Decision.deny("TOOL_NOT_OFFERED");
        }
        ToolRegistry.Entry entry = registry.find(toolKey).orElseThrow();
        AccessDecision decision = decisions.decide(AccessRequest.of(userId, entry.tool().operation(), projectId)
                .withContent(entry.tool().contentScopes()));
        if (decision instanceof AccessDecision.Deny deny) {
            audit.recordIndependently(new AuditEvent(userId, AuditEvent.ActorType.AGENT, "AGENT_TOOL_REFUSED", projectId,
                    Map.of("sessionId", sessionId.toString(), "role", role, "tool", toolKey,
                            "reason", deny.reason().name()), AuditEvent.Outcome.DENIED));
            return Decision.deny(deny.reason().name());
        }
        return new Decision(true, "ALLOWED", entry);
    }
}
