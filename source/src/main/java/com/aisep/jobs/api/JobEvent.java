package com.aisep.jobs.api;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A progress event of a job. It is stored in {@code job_events} for replay and also published as
 * a Spring application event so live streams can forward it.
 */
public record JobEvent(
        long eventId,
        UUID jobId,
        @Nullable UUID projectId,
        @Nullable UUID requestedBy,
        String eventType,
        String payloadJson,
        Instant createdAt) {}
