package com.aisep.agent.application;

import com.aisep.access.api.ContentScope;
import com.aisep.agent.infrastructure.JdbcAgentStore;
import com.aisep.agent.infrastructure.JdbcAgentStore.MessageRow;
import com.aisep.agent.infrastructure.JdbcAgentStore.SessionRow;
import com.aisep.agent.infrastructure.JdbcAgentStore.ToolCallRow;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.api.AgentDefinitions;
import com.aisep.ai.api.AgentDefinitions.AgentDefinition;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.api.AiCall;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.AiEvent;
import com.aisep.ai.api.AiGateway;
import com.aisep.ai.api.AiProviderException;
import com.aisep.ai.api.AiStopReason;
import com.aisep.ai.api.AiTurnResult;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.governance.api.ContentGate;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobOutcome;
import com.aisep.jobs.spi.StepState;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectSummary;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The agent loop (SDD 6.3), run as a job. Each step is one model turn through the AI gateway plus
 * the tool calls it asked for; everything is persisted after each step so a session continues after
 * a restart from its last completed step (FR-AI-007). Before every turn and every tool call the
 * requester's rights are checked again (BR-04, BR-05); cancellation and revocation take effect at
 * the next event, tool step or wait tick (FR-AI-013).
 */
@Component
public class AgentRunner {

    private static final Logger log = LoggerFactory.getLogger(AgentRunner.class);
    private static final Duration CHILD_MAX_WAIT = Duration.ofHours(2);

    private final JdbcAgentStore store;
    private final AgentDefinitions definitions;
    private final AiGateway gateway;
    private final ToolGuard guard;
    private final PromptAssembler prompts;
    private final ProjectDirectory projects;
    private final JobScheduler jobs;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    AgentRunner(JdbcAgentStore store, AgentDefinitions definitions, AiGateway gateway, ToolGuard guard,
            PromptAssembler prompts, ProjectDirectory projects, JobScheduler jobs, AuditRecorder audit, JsonMapper json,
            Clock clock) {
        this.store = store;
        this.definitions = definitions;
        this.gateway = gateway;
        this.guard = guard;
        this.prompts = prompts;
        this.projects = projects;
        this.jobs = jobs;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    /** Thrown inside the loop to end the session with a status. */
    private static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String status;
        final transient JobOutcome outcome;

        Stop(String status, String detail, JobOutcome outcome) {
            super(detail, null, false, false);
            this.status = status;
            this.outcome = outcome;
        }
    }

    JobOutcome run(JobContext context, AgentRole role) {
        UUID sessionId = UUID.fromString(json.readTree(context.payloadJson()).get("sessionId").asString());
        SessionRow session = store.session(sessionId).orElseThrow(() -> new IllegalStateException("Session missing"));
        if (!Set.of("QUEUED", "RUNNING", "PAUSED_BUDGET", "BLOCKED_OPT_IN", "PAUSED_PROVIDER").contains(session.status())) {
            return JobOutcome.succeeded(json.writeValueAsString(Map.of("sessionId", sessionId.toString(),
                    "status", session.status())));
        }
        AgentDefinition definition = definitions.version(role, session.definitionVersion())
                .orElseThrow(() -> new IllegalStateException("Definition version missing"));
        store.setStatus(sessionId, "RUNNING", null, clock.instant(), false);
        try {
            String finalStatus = loop(context, session, definition);
            String detail = switch (finalStatus) {
                case "STEP_LIMIT" -> "The step limit of " + definition.maxSteps() + " was reached.";
                default -> null;
            };
            finish(session, finalStatus, detail);
            return JobOutcome.succeeded(json.writeValueAsString(Map.of("sessionId", sessionId.toString(),
                    "status", finalStatus)));
        } catch (Stop stop) {
            boolean finished = !stop.status.startsWith("PAUSED") && !"BLOCKED_OPT_IN".equals(stop.status)
                    && !"RUNNING".equals(stop.status);
            store.setStatus(sessionId, stop.status, stop.getMessage(), clock.instant(), finished);
            context.progress("agent.session", Map.of("sessionId", sessionId.toString(), "status", stop.status));
            return stop.outcome;
        }
    }

    private void finish(SessionRow session, String status, @org.jspecify.annotations.Nullable String detail) {
        store.setStatus(session.id(), status, detail, clock.instant(), true);
        audit.record(new AuditEvent(session.requestedBy(), AuditEvent.ActorType.AGENT, "AGENT_SESSION_FINISHED",
                session.projectId(), Map.of("sessionId", session.id().toString(), "role", session.role(), "status", status),
                AuditEvent.Outcome.SUCCESS));
    }

    private void checkpoint(JobContext context) {
        if (context.permissionRevoked() || !context.checkAccess()) {
            throw new Stop("CANCELLED_PERMISSION", "The requester is no longer authorized.",
                    JobOutcome.cancelledForPermission("The requester is no longer authorized"));
        }
        if (context.cancelRequested()) {
            throw new Stop("CANCELLED", "Cancelled by request.", JobOutcome.cancelled("Cancelled by request"));
        }
    }

    private String loop(JobContext context, SessionRow session, AgentDefinition definition) {
        UUID sessionId = session.id();
        if (store.messages(sessionId).isEmpty()) {
            store.insertMessage(Ids.newId(), sessionId, "USER", prompts.toJson(List.of(new AiContent.Text(PromptAssembler.START))),
                    clock.instant());
        }
        ProjectSummary project = projects.find(session.projectId()).orElseThrow();
        List<AiContent.ToolSpec> tools = prompts.offeredTools(definition);
        boolean continueTurn = false;
        while (true) {
            checkpoint(context);
            List<MessageRow> rows = store.messages(sessionId);
            MessageRow last = rows.getLast();
            if ("ASSISTANT".equals(last.role()) && !continueTurn) {
                List<AiContent.ToolCall> calls = prompts.fromJson(last.contentJson()).stream()
                        .filter(AiContent.ToolCall.class::isInstance).map(AiContent.ToolCall.class::cast).toList();
                if (calls.isEmpty()) {
                    return "COMPLETED";
                }
                List<AiContent.Block> results = runTools(context, session, definition, last, calls);
                store.insertMessage(Ids.newId(), sessionId, "USER", prompts.toJson(results), clock.instant());
                continue;
            }
            SessionRow current = store.session(sessionId).orElseThrow();
            if (current.stepCount() >= definition.maxSteps()) {
                return "STEP_LIMIT";
            }
            List<AiContent.Message> messages = new ArrayList<>();
            for (MessageRow m : rows) {
                messages.add(new AiContent.Message("USER".equals(m.role()) ? AiContent.Role.USER : AiContent.Role.ASSISTANT,
                        prompts.fromJson(m.contentJson())));
            }
            AiCall call = new AiCall(session.requestedBy(), session.projectId(), context.jobId(),
                    AgentRole.valueOf(session.role()),
                    List.of(prompts.taskBlock(project, session.role(), session.goal(), definition, current.stepCount())),
                    messages, tools, scopes(current, AgentRole.valueOf(session.role())), context.correlationId());
            AiTurnResult result = turn(context, sessionId, call);
            if (context.permissionRevoked() || !context.checkAccess()) {
                // ISS-08: the in-flight response is discarded.
                throw new Stop("CANCELLED_PERMISSION", "The requester is no longer authorized.",
                        JobOutcome.cancelledForPermission("The requester is no longer authorized"));
            }
            if (result.stopReason() == AiStopReason.CANCELLED) {
                throw new Stop("CANCELLED", "Cancelled by request.", JobOutcome.cancelled("Cancelled by request"));
            }
            store.incrementSteps(sessionId, clock.instant());
            if (result.content().isEmpty()) {
                store.insertMessage(Ids.newId(), sessionId, "ASSISTANT",
                        prompts.toJson(List.of(new AiContent.Text("(no content)"))), clock.instant());
            } else {
                store.insertMessage(Ids.newId(), sessionId, "ASSISTANT", prompts.toJson(result.content()), clock.instant());
            }
            context.progress("agent.turn", Map.of("sessionId", sessionId.toString(), "stopReason", result.stopReason().name(),
                    "toolCalls", result.toolCalls().size()));
            switch (result.stopReason()) {
                case REFUSAL -> throw new Stop("FAILED", "The model declined the task.",
                        JobOutcome.failed("MODEL_REFUSED", "The model declined the task."));
                case CONTEXT_EXCEEDED -> throw new Stop("FAILED", "The conversation exceeds the model's context window.",
                        JobOutcome.failed("CONTEXT_EXCEEDED", "The conversation exceeds the model's context window."));
                case PAUSE_TURN -> continueTurn = true;
                default -> continueTurn = false;
            }
            if (result.stopReason() == AiStopReason.MAX_TOKENS && result.toolCalls().isEmpty()) {
                throw new Stop("FAILED", "The answer was cut off at the output token limit.",
                        JobOutcome.failed("MAX_TOKENS", "The answer was cut off at the output token limit."));
            }
        }
    }

    /** The call's scopes: the role operation's own scope and every scope of content the session has seen (SEC-44). */
    private Set<ContentScope> scopes(SessionRow session, AgentRole role) {
        Set<ContentScope> scopes = EnumSet.noneOf(ContentScope.class);
        ContentScope own = AgentRoles.runOperation(role).spec().cloudScope();
        if (own != null) {
            scopes.add(own);
        }
        for (JsonNode n : json.readTree(session.contentScopesJson())) {
            scopes.add(ContentScope.valueOf(n.asString()));
        }
        return scopes;
    }

    private AiTurnResult turn(JobContext context, UUID sessionId, AiCall call) {
        TextRelay relay = new TextRelay(context, sessionId);
        try {
            return gateway.converse(call, event -> {
                switch (event) {
                    case AiEvent.TextDelta d -> relay.add(d.text());
                    case AiEvent.Retrying r -> {
                        relay.flush();
                        context.progress("agent.retry", Map.of("sessionId", sessionId.toString(), "attempt", r.attempt(),
                                "reason", r.reason()));
                    }
                    default -> { }
                }
            }, () -> context.cancelRequested() || context.permissionRevoked());
        } catch (AiGateway.Refused e) {
            if ("BUDGET_EXHAUSTED".equals(e.code())) {
                throw new Stop("PAUSED_BUDGET", e.getMessage(), JobOutcome.paused(JobStatus.PAUSED_BUDGET, e.getMessage()));
            }
            throw new Stop("FAILED", e.getMessage(), JobOutcome.failed(e.code(), e.getMessage()));
        } catch (ContentGate.ContentBlocked e) {
            throw new Stop("BLOCKED_OPT_IN", e.getMessage(), JobOutcome.paused(JobStatus.PAUSED_BLOCKED, e.getMessage()));
        } catch (AiProviderException e) {
            log.warn("Agent session {} turn failed: {}", sessionId, e.code());
            if (e.retryable()) {
                // NFR-REL-02: an outage the gateway's retries did not outlast pauses the session with its
                // cause; nothing is lost, and resuming it repeats the turn.
                String why = "The AI provider is unavailable (" + e.code() + ") after retries with backoff. "
                        + "Resume the session when the provider is back.";
                throw new Stop("PAUSED_PROVIDER", why, JobOutcome.paused(JobStatus.PAUSED_BLOCKED, why));
            }
            throw new Stop("FAILED", e.getMessage(), JobOutcome.failed(e.code(), e.getMessage()));
        } finally {
            relay.flush();
        }
    }

    // Tools ------------------------------------------------------------------------------------------

    private List<AiContent.Block> runTools(JobContext context, SessionRow session, AgentDefinition definition,
            MessageRow message, List<AiContent.ToolCall> calls) {
        List<AiContent.Block> results = new ArrayList<>();
        for (AiContent.ToolCall call : calls) {
            checkpoint(context);
            ToolCallRow existing = store.toolCall(session.id(), call.id()).orElse(null);
            if (existing != null && existing.resultJson() != null) {
                JsonNode r = json.readTree(existing.resultJson());
                results.add(new AiContent.ToolResult(call.id(), r.path("content").asString(), existing.error()));
                continue;
            }
            ToolGuard.Decision decision = guard.check(session.id(), session.requestedBy(), session.projectId(),
                    session.role(), definition.allowedTools(), call.name());
            Instant now = clock.instant();
            if (!decision.allowed()) {
                String content = "Refused: " + decision.reason() + ". This tool call was not executed.";
                if (existing == null) {
                    store.insertToolCall(new ToolCallRow(Ids.newId(), session.id(), message.id(), call.id(), call.name(),
                            safeJson(call.inputJson()), "DENIED", decision.reason(), resultJson(content), true, null, now, now));
                }
                context.progress("agent.tool", Map.of("sessionId", session.id().toString(), "tool", call.name(),
                        "decision", "DENIED", "reason", decision.reason()));
                results.add(new AiContent.ToolResult(call.id(), content, true));
                continue;
            }
            UUID rowId = existing == null ? Ids.newId() : existing.id();
            if (existing == null) {
                store.insertToolCall(new ToolCallRow(rowId, session.id(), message.id(), call.id(), call.name(),
                        safeJson(call.inputJson()), "ALLOWED", null, null, false, null, now, null));
            }
            ToolProvider.Result result = execute(context, session, decision.entry(), call, rowId, existing);
            String rendered = PromptAssembler.render(result);
            store.completeToolCall(rowId, resultJson(rendered), result.error(), result.childJobId(), clock.instant());
            if (!result.contentScopes().isEmpty()) {
                addScopes(session.id(), result.contentScopes());
            }
            context.progress("agent.tool", Map.of("sessionId", session.id().toString(), "tool", call.name(),
                    "decision", "ALLOWED", "error", result.error()));
            results.add(new AiContent.ToolResult(call.id(), rendered, result.error()));
        }
        return results;
    }

    private ToolProvider.Result execute(JobContext context, SessionRow session, ToolRegistry.Entry entry,
            AiContent.ToolCall call, UUID rowId, ToolCallRow existing) {
        ToolProvider.Invocation invocation = new ToolProvider.Invocation(session.id(), context.jobId(), session.projectId(),
                session.requestedBy(), session.role(), call.name(), safeJson(call.inputJson()));
        String stepKey = "tool:" + call.id();
        StepState step = context.step(stepKey);
        UUID child = existing == null ? null : existing.childJobId();
        ToolProvider.Result result;
        if (child != null) {
            result = ToolProvider.Result.started(child, "Waiting for the job started earlier.");
        } else if (step.status() == StepState.Status.STARTED) {
            return ToolProvider.Result.error("The previous attempt of this tool call was interrupted and its outcome is "
                    + "unknown. Check the current state before repeating it.");
        } else {
            context.stepStarted(stepKey);
            try {
                result = entry.provider().execute(invocation);
            } catch (RuntimeException e) {
                log.warn("Tool {} failed in session {}", call.name(), session.id(), e);
                result = ToolProvider.Result.error("The tool failed: " + e.getClass().getSimpleName());
            }
            context.stepCompleted(stepKey, result.childJobId() == null ? null : result.childJobId().toString());
        }
        if (result.childJobId() == null) {
            return result;
        }
        store.setChildJob(rowId, result.childJobId());
        return waitForChild(context, entry, invocation, result.childJobId());
    }

    /**
     * Collects the answer of a job a tool started. While the child runs, the session's job is
     * suspended in {@code PAUSED_CHILD} rather than holding a worker (D-105); the platform queues it
     * again when the child ends and the call is replayed from its recorded child job. Cancellation
     * or revocation cancels the child as well (FR-AI-013).
     */
    private ToolProvider.Result waitForChild(JobContext context, ToolRegistry.Entry entry,
            ToolProvider.Invocation invocation, UUID childJobId) {
        JobView child = jobs.find(childJobId).orElseThrow();
        if (child.status().isTerminal()) {
            return entry.provider().childFinished(invocation, childJobId, child.status().name(), child.resultJson());
        }
        if (context.cancelRequested() || context.permissionRevoked() || !context.checkAccess()) {
            jobs.requestCancel(childJobId, "The agent session was stopped");
            checkpoint(context);
        }
        if (clock.instant().isAfter(child.createdAt().plus(CHILD_MAX_WAIT))) {
            jobs.requestCancel(childJobId, "The agent session stopped waiting");
            return ToolProvider.Result.error("The job did not finish within " + CHILD_MAX_WAIT.toHours() + " hours.");
        }
        throw new Stop("RUNNING", "Waiting for job " + childJobId + ".",
                JobOutcome.paused(JobStatus.PAUSED_CHILD, "Waiting for job " + childJobId));
    }

    private void addScopes(UUID sessionId, Set<ContentScope> added) {
        SessionRow s = store.session(sessionId).orElseThrow();
        Set<String> all = new java.util.TreeSet<>();
        json.readTree(s.contentScopesJson()).forEach(n -> all.add(n.asString()));
        added.forEach(c -> all.add(c.name()));
        store.setContentScopes(sessionId, json.writeValueAsString(all));
    }

    private String resultJson(String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("content", content);
        return json.writeValueAsString(m);
    }

    /** Tool input as a JSON object; anything else from the model becomes an empty object. */
    private String safeJson(String raw) {
        try {
            JsonNode n = json.readTree(raw);
            return n.isObject() ? json.writeValueAsString(n) : "{}";
        } catch (RuntimeException e) {
            return "{}";
        }
    }

    /** Batches streamed text into job events so the browser sees progress within about a second (FR-AI-008). */
    private static final class TextRelay {
        private final JobContext context;
        private final UUID sessionId;
        private final StringBuilder buffer = new StringBuilder();
        private long lastFlush = System.nanoTime();

        TextRelay(JobContext context, UUID sessionId) {
            this.context = context;
            this.sessionId = sessionId;
        }

        void add(String text) {
            buffer.append(text);
            if (buffer.length() > 2000 || System.nanoTime() - lastFlush > 300_000_000L) {
                flush();
            }
        }

        void flush() {
            if (!buffer.isEmpty()) {
                context.progress("agent.text", Map.of("sessionId", sessionId.toString(), "text", buffer.toString()));
                buffer.setLength(0);
            }
            lastFlush = System.nanoTime();
        }
    }
}
