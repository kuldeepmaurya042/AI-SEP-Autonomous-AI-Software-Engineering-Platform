package com.aisep.audit.api;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One auditable fact. {@code target} holds identifiers and non-sensitive attributes only; it must
 * never contain passwords, tokens, keys or file contents (FR-AUD-005).
 */
public record AuditEvent(
        @Nullable UUID actorId,
        ActorType actorType,
        String eventType,
        @Nullable UUID projectId,
        Map<String, Object> target,
        Outcome outcome) {

    public enum ActorType {
        USER,
        SYSTEM,
        AGENT
    }

    public enum Outcome {
        SUCCESS,
        DENIED,
        FAILURE
    }

    public AuditEvent {
        Objects.requireNonNull(actorType, "actorType");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(outcome, "outcome");
        target = Map.copyOf(new TreeMap<>(target));
    }

    public static AuditEvent byUser(
            UUID userId,
            String eventType,
            @Nullable UUID projectId,
            Map<String, Object> target,
            Outcome outcome) {
        return new AuditEvent(userId, ActorType.USER, eventType, projectId, target, outcome);
    }

    public static AuditEvent bySystem(
            String eventType, @Nullable UUID projectId, Map<String, Object> target, Outcome outcome) {
        return new AuditEvent(null, ActorType.SYSTEM, eventType, projectId, target, outcome);
    }
}
