package com.aisep.jobs.api;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A request to run work asynchronously. {@code requestedBy} is the only authorization context a
 * job keeps: handlers re-check that user's current rights at every step (SRS BR-04).
 */
public record JobRequest(
        String type,
        ConcurrencyClass concurrencyClass,
        String payloadJson,
        @Nullable UUID projectId,
        @Nullable UUID requestedBy,
        @Nullable String idempotencyKey,
        @Nullable UUID parentJobId,
        int priority,
        @Nullable Instant runAfter,
        int maxAttempts) {

    public static final int DEFAULT_PRIORITY = 100;
    public static final int DEFAULT_MAX_ATTEMPTS = 3;

    public JobRequest {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(concurrencyClass, "concurrencyClass");
        Objects.requireNonNull(payloadJson, "payloadJson");
        if (type.isBlank() || type.length() > 100) {
            throw new IllegalArgumentException("type must be 1..100 characters");
        }
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 200)) {
            throw new IllegalArgumentException("idempotencyKey must be 1..200 characters");
        }
        if (maxAttempts < 1 || maxAttempts > 20) {
            throw new IllegalArgumentException("maxAttempts must be 1..20");
        }
    }

    public static JobRequest of(String type, ConcurrencyClass concurrencyClass, String payloadJson) {
        return new JobRequest(
                type,
                concurrencyClass,
                payloadJson,
                null,
                null,
                null,
                null,
                DEFAULT_PRIORITY,
                null,
                DEFAULT_MAX_ATTEMPTS);
    }

    public JobRequest forProject(@Nullable UUID project) {
        return new JobRequest(type, concurrencyClass, payloadJson, project, requestedBy,
                idempotencyKey, parentJobId, priority, runAfter, maxAttempts);
    }

    public JobRequest requestedBy(@Nullable UUID user) {
        return new JobRequest(type, concurrencyClass, payloadJson, projectId, user,
                idempotencyKey, parentJobId, priority, runAfter, maxAttempts);
    }

    public JobRequest withIdempotencyKey(@Nullable String key) {
        return new JobRequest(type, concurrencyClass, payloadJson, projectId, requestedBy,
                key, parentJobId, priority, runAfter, maxAttempts);
    }

    public JobRequest withParent(@Nullable UUID parent) {
        return new JobRequest(type, concurrencyClass, payloadJson, projectId, requestedBy,
                idempotencyKey, parent, priority, runAfter, maxAttempts);
    }

    public JobRequest withPriority(int newPriority) {
        return new JobRequest(type, concurrencyClass, payloadJson, projectId, requestedBy,
                idempotencyKey, parentJobId, newPriority, runAfter, maxAttempts);
    }

    public JobRequest runAfter(@Nullable Instant time) {
        return new JobRequest(type, concurrencyClass, payloadJson, projectId, requestedBy,
                idempotencyKey, parentJobId, priority, time, maxAttempts);
    }

    public JobRequest withMaxAttempts(int attempts) {
        return new JobRequest(type, concurrencyClass, payloadJson, projectId, requestedBy,
                idempotencyKey, parentJobId, priority, runAfter, attempts);
    }
}
