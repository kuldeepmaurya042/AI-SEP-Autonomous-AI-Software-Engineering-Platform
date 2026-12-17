package com.aisep.audit.api;

import java.time.Instant;

/**
 * Published, inside the recording transaction, for every audit record written. Listeners that
 * must commit with the business change (in-app notifications, M17) use a before-commit
 * transactional listener; the record itself is the source of truth.
 */
public record AuditRecorded(long seq, Instant occurredAt, AuditEvent event) {}
