package com.aisep.agent.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.agent.api.AgentSessions;
import com.aisep.agent.infrastructure.JdbcAgentStore;
import com.aisep.agent.infrastructure.JdbcAgentStore.SessionRow;
import com.aisep.ai.api.AgentDefinitions;
import com.aisep.ai.api.AgentDefinitions.AgentDefinition;
import com.aisep.ai.api.AgentRole;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.jobs.api.ConcurrencyClass;
import com.aisep.jobs.api.JobRequest;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobStatus;
import com.aisep.jobs.api.JobView;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Starting, reading and cancelling agent sessions (SDD 13.2 "Agents"). */
@Service
public class AgentSessionService implements AgentSessions {

    private final JdbcAgentStore store;
    private final AgentDefinitions definitions;
    private final AccessDecisions decisions;
    private final JobScheduler jobs;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;

    AgentSessionService(JdbcAgentStore store, AgentDefinitions definitions, AccessDecisions decisions, JobScheduler jobs,
            AuditRecorder audit, TransactionTemplate tx, JsonMapper json, Clock clock) {
        this.store = store;
        this.definitions = definitions;
        this.decisions = decisions;
        this.jobs = jobs;
        this.audit = audit;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public Started start(UUID userId, UUID projectId, AgentRole role, String goal, @Nullable UUID taskId,
            @Nullable String idempotencyKey) {
        decisions.require(AccessRequest.of(userId, AgentRoles.runOperation(role), projectId));
        if (goal.isBlank() || goal.length() > 20_000) {
            throw new Errors.BadRequest("GOAL_INVALID", "Describe the task in 1 to 20 000 characters.");
        }
        AgentDefinition definition = definitions.active(role);
        if (definition.modelId() == null) {
            throw new Errors.RuleViolation("MODEL_NOT_CONFIGURED", "The " + role + " agent has no model assigned yet. "
                    + "An administrator assigns one on the AI page.");
        }
        return tx.execute(status -> {
            UUID sessionId = Ids.newId();
            Instant now = clock.instant();
            store.insertSession(new SessionRow(sessionId, projectId, taskId, role.name(), definition.version(),
                    definition.modelId(), userId, null, goal.trim(), "QUEUED", 0, "[]", null, now, now, null));
            JobView job = jobs.submit(JobRequest.of(AgentRoles.jobType(role), ConcurrencyClass.AGENT_SESSION,
                    json.writeValueAsString(Map.of("sessionId", sessionId.toString())))
                    .forProject(projectId).requestedBy(userId).withIdempotencyKey(idempotencyKey).withMaxAttempts(3));
            SessionRow existing = store.sessionByJob(job.id()).orElse(null);
            if (existing != null) {
                // The idempotency key matched an earlier request: return that session.
                status.setRollbackOnly();
                return new Started(existing.id(), job.id());
            }
            store.setJob(sessionId, job.id());
            audit.record(AuditEvent.byUser(userId, "AGENT_SESSION_STARTED", projectId, Map.of("sessionId",
                    sessionId.toString(), "role", role.name(), "definitionVersion", definition.version(),
                    "model", definition.modelId()), AuditEvent.Outcome.SUCCESS));
            return new Started(sessionId, job.id());
        });
    }

    @Override
    public java.util.Optional<Outcome> outcome(UUID sessionId) {
        return store.session(sessionId).map(s -> {
            // A job cancelled while suspended never ran the session again: report the job's end.
            if (s.finishedAt() == null && s.jobId() != null) {
                JobView job = jobs.find(s.jobId()).orElse(null);
                if (job != null && job.status().isTerminal() && job.status() != JobStatus.SUCCEEDED) {
                    return new Outcome(job.status().name(), job.statusReason());
                }
            }
            return new Outcome(s.status(), s.detail());
        });
    }

    public SessionRow session(UUID sessionId) {
        return store.session(sessionId).orElseThrow(() -> new Errors.NotFound("The agent session"));
    }

    public List<SessionRow> sessions(UUID projectId) {
        return store.sessions(projectId, 100);
    }

    public List<JdbcAgentStore.MessageRow> messages(UUID sessionId) {
        return store.messages(sessionId);
    }

    public List<JdbcAgentStore.ToolCallRow> toolCalls(UUID sessionId) {
        return store.toolCalls(sessionId);
    }

    /** Cancels the session's job; the runner stops at the next event or tool step and cancels child jobs (FR-AI-013). */
    public SessionRow cancel(UUID userId, UUID sessionId) {
        SessionRow s = session(sessionId);
        decisions.require(AccessRequest.of(userId, AgentRoles.runOperation(AgentRole.valueOf(s.role())), s.projectId()));
        if (s.jobId() != null) {
            jobs.requestCancel(s.jobId(), "Cancelled by the user");
            // A suspended or queued session job is cancelled at once and will not run again to say so.
            JobView job = jobs.find(s.jobId()).orElse(null);
            if (s.finishedAt() == null && job != null && job.status() == JobStatus.CANCELLED) {
                store.setStatus(sessionId, "CANCELLED", "Cancelled by the user", clock.instant(), true);
            }
        }
        audit.record(AuditEvent.byUser(userId, "AGENT_SESSION_CANCEL_REQUESTED", s.projectId(),
                Map.of("sessionId", sessionId.toString()), AuditEvent.Outcome.SUCCESS));
        return session(sessionId);
    }
}
