package com.aisep.agent.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.agent.api.AgentSessions;
import com.aisep.agent.application.AgentSessionService;
import com.aisep.agent.infrastructure.JdbcAgentStore;
import com.aisep.agent.infrastructure.JdbcAgentStore.SessionRow;
import com.aisep.ai.api.AgentRole;
import com.aisep.identity.api.CurrentUser;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Agent sessions (SDD 13.2 "Agents"). Starting and cancelling also require the role's run
 * operation, checked in the service for the role in the request (BR-06).
 */
@RestController
class AgentController {

    record StartRequest(@NotBlank @Size(max = 20_000) String goal) {}

    record SessionView(UUID id, UUID projectId, String role, int definitionVersion, @Nullable String modelId,
            UUID requestedBy, @Nullable UUID jobId, String goal, String status, int stepCount, List<String> contentScopes,
            @Nullable String detail, Instant createdAt, Instant updatedAt, @Nullable Instant finishedAt) {}

    record MessageView(int seq, String role, JsonNode content, Instant createdAt) {}

    record ToolCallView(String toolCallId, String toolKey, JsonNode input, String decision, @Nullable String denyReason,
            @Nullable String result, boolean error, @Nullable UUID childJobId, Instant createdAt,
            @Nullable Instant finishedAt) {}

    private final AgentSessionService sessions;
    private final JsonMapper json;

    AgentController(AgentSessionService sessions, JsonMapper json) {
        this.sessions = sessions;
        this.json = json;
    }

    private static AgentRole role(String raw) {
        try {
            return AgentRole.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw new Errors.NotFound("The agent role");
        }
    }

    @PostMapping("/api/v1/projects/{id}/agents/{role}/sessions")
    @RequiresAccess(value = Operation.PROJECT_READ, projectIdParam = "id")
    ResponseEntity<AgentSessions.Started> start(@PathVariable UUID id, @PathVariable String role,
            @Valid @RequestBody StartRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key) {
        AgentSessions.Started started = sessions.start(CurrentUser.require().userId(), id, role(role), body.goal(), null, key);
        return ResponseEntity.status(HttpStatus.ACCEPTED).header("Location", "/api/v1/jobs/" + started.jobId()).body(started);
    }

    @GetMapping("/api/v1/projects/{id}/agent-sessions")
    @RequiresAccess(value = Operation.AGENT_SESSION_READ, projectIdParam = "id")
    List<SessionView> list(@PathVariable UUID id) {
        return sessions.sessions(id).stream().map(this::view).toList();
    }

    @GetMapping("/api/v1/agent-sessions/{sessionId}")
    @RequiresAccess(value = Operation.AGENT_SESSION_READ, resourceType = "agent-session", resourceIdParam = "sessionId")
    SessionView get(@PathVariable UUID sessionId) {
        return view(sessions.session(sessionId));
    }

    @GetMapping("/api/v1/agent-sessions/{sessionId}/messages")
    @RequiresAccess(value = Operation.AGENT_SESSION_READ, resourceType = "agent-session", resourceIdParam = "sessionId")
    List<MessageView> messages(@PathVariable UUID sessionId) {
        return sessions.messages(sessionId).stream()
                .map(m -> new MessageView(m.seq(), m.role(), json.readTree(m.contentJson()), m.createdAt())).toList();
    }

    @GetMapping("/api/v1/agent-sessions/{sessionId}/tool-calls")
    @RequiresAccess(value = Operation.AGENT_SESSION_READ, resourceType = "agent-session", resourceIdParam = "sessionId")
    List<ToolCallView> toolCalls(@PathVariable UUID sessionId) {
        return sessions.toolCalls(sessionId).stream().map(c -> new ToolCallView(c.toolCallId(), c.toolKey(),
                json.readTree(c.inputJson()), c.decision(), c.denyReason(),
                c.resultJson() == null ? null : json.readTree(c.resultJson()).path("content").asString(), c.error(),
                c.childJobId(), c.createdAt(), c.finishedAt())).toList();
    }

    @PostMapping("/api/v1/agent-sessions/{sessionId}/cancel")
    @RequiresAccess(value = Operation.JOB_CONTROL, resourceType = "agent-session", resourceIdParam = "sessionId")
    SessionView cancel(@PathVariable UUID sessionId) {
        return view(sessions.cancel(CurrentUser.require().userId(), sessionId));
    }

    private SessionView view(SessionRow s) {
        List<String> scopes = new java.util.ArrayList<>();
        json.readTree(s.contentScopesJson()).forEach(n -> scopes.add(n.asString()));
        return new SessionView(s.id(), s.projectId(), s.role(), s.definitionVersion(), s.modelId(), s.requestedBy(), s.jobId(),
                s.goal(), s.status(), s.stepCount(), scopes, s.detail(), s.createdAt(), s.updatedAt(), s.finishedAt());
    }

    /** Server-side project resolution for agent sessions (SEC-02). */
    @Component
    static class SessionResolver implements ProjectResolver {
        private final JdbcAgentStore store;

        SessionResolver(JdbcAgentStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "agent-session";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.projectOf(UUID.fromString(resourceId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
