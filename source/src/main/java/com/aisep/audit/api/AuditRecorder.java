package com.aisep.audit.api;

/** Writes audit records. */
public interface AuditRecorder {

    /**
     * Records the event inside the caller's transaction, so the record exists only if the business
     * change commits. Use this for successful state changes.
     */
    void record(AuditEvent event);

    /**
     * Records the event in its own transaction, so it survives even if the caller rolls back. Use
     * this for denials and failures.
     */
    void recordIndependently(AuditEvent event);
}
