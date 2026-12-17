-- Audit: append-only, hash-chained log (FR-AUD-002, FR-AUD-003, SDD 12.3).
CREATE TABLE audit_log (
    seq             BIGINT PRIMARY KEY CHECK (seq > 0),
    occurred_at     TIMESTAMPTZ NOT NULL,
    actor_id        UUID,
    actor_type      TEXT NOT NULL CHECK (actor_type IN ('USER', 'SYSTEM', 'AGENT')),
    event_type      TEXT NOT NULL,
    project_id      UUID,
    target_json     TEXT NOT NULL,
    outcome         TEXT NOT NULL CHECK (outcome IN ('SUCCESS', 'DENIED', 'FAILURE')),
    correlation_id  TEXT NOT NULL,
    prev_hash       BYTEA NOT NULL CHECK (length(prev_hash) = 32),
    hash            BYTEA NOT NULL CHECK (length(hash) = 32)
);

CREATE INDEX ix_audit_log_actor ON audit_log (actor_id, seq DESC);
CREATE INDEX ix_audit_log_project ON audit_log (project_id, seq DESC);
CREATE INDEX ix_audit_log_event_type ON audit_log (event_type, seq DESC);
CREATE INDEX ix_audit_log_occurred_at ON audit_log (occurred_at);

-- Defence in depth: no role may rewrite history through UPDATE or DELETE.
CREATE FUNCTION audit_log_reject_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only';
END
$$;

CREATE TRIGGER audit_log_append_only
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_reject_change();

CREATE TRIGGER audit_log_no_truncate
    BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_reject_change();

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE, TRUNCATE ON audit_log FROM ${appRole}';
        EXECUTE 'GRANT SELECT, INSERT ON audit_log TO ${appRole}';
    END IF;
END
$$;
