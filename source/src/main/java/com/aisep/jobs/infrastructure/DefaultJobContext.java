package com.aisep.jobs.infrastructure;

import com.aisep.jobs.api.JobEvent;
import com.aisep.jobs.spi.JobAuthorizer;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.StepState;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

/** {@link JobContext} for one claimed job attempt. */
final class DefaultJobContext implements JobContext {

    private final JdbcJobStore.JobRow row;
    private final JdbcJobStore store;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private volatile boolean cancelRequested;
    private volatile boolean leaseLost;
    private volatile boolean permissionRevoked;
    private final @Nullable String operation;
    private final @Nullable JobAuthorizer authorizer;

    DefaultJobContext(
            JdbcJobStore.JobRow row,
            JdbcJobStore store,
            ApplicationEventPublisher events,
            JsonMapper json,
            @Nullable String operation,
            @Nullable JobAuthorizer authorizer) {
        this.row = row;
        this.operation = operation;
        this.authorizer = authorizer;
        this.store = store;
        this.events = events;
        this.json = json;
        this.cancelRequested = row.cancelRequested();
    }

    @Override
    public UUID jobId() {
        return row.id();
    }

    @Override
    public String jobType() {
        return row.type();
    }

    @Override
    public String payloadJson() {
        return row.payloadJson();
    }

    @Override
    public int attempt() {
        return row.attempt();
    }

    @Override
    public @Nullable UUID projectId() {
        return row.projectId();
    }

    @Override
    public @Nullable UUID requestedBy() {
        return row.requestedBy();
    }

    @Override
    public String correlationId() {
        return row.correlationId();
    }

    @Override
    public boolean cancelRequested() {
        return cancelRequested || leaseLost;
    }

    @Override
    public boolean checkAccess() {
        if (operation == null) {
            return true;
        }
        UUID requester = row.requestedBy();
        boolean allowed = requester != null && authorizer != null
                && authorizer.mayProceed(requester, operation, row.projectId());
        if (!allowed) {
            permissionRevoked = true;
            cancelRequested = true;
        }
        return allowed;
    }

    @Override
    public boolean permissionRevoked() {
        return permissionRevoked;
    }

    @Nullable String operation() {
        return operation;
    }

    void markCancelRequested() {
        cancelRequested = true;
    }

    void markLeaseLost() {
        leaseLost = true;
    }

    boolean leaseLost() {
        return leaseLost;
    }

    @Override
    public StepState step(String stepKey) {
        return store.step(row.id(), stepKey);
    }

    @Override
    public void stepStarted(String stepKey) {
        store.upsertStep(row.id(), stepKey, StepState.Status.STARTED, null);
    }

    @Override
    public void stepCompleted(String stepKey, @Nullable String externalRef) {
        store.upsertStep(row.id(), stepKey, StepState.Status.COMPLETED, externalRef);
    }

    @Override
    public void progress(String eventType, Map<String, Object> payload) {
        JobEvent event =
                store.insertEvent(
                        row.id(),
                        row.projectId(),
                        row.requestedBy(),
                        eventType,
                        json.writeValueAsString(payload));
        events.publishEvent(event);
    }

    JdbcJobStore.JobRow row() {
        return row;
    }
}
