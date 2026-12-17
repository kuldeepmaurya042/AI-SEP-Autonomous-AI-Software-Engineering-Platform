package com.aisep.jobs.api;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Read model of a job. */
public record JobView(
        UUID id,
        String type,
        ConcurrencyClass concurrencyClass,
        JobStatus status,
        @Nullable UUID projectId,
        @Nullable UUID requestedBy,
        @Nullable UUID parentJobId,
        int attempt,
        int maxAttempts,
        boolean cancelRequested,
        @Nullable String statusReason,
        @Nullable String errorCode,
        @Nullable String errorMessage,
        @Nullable String resultJson,
        String correlationId,
        Instant createdAt,
        @Nullable Instant startedAt,
        @Nullable Instant finishedAt) {}
