-- Phase 6, DATA-09: AI-SEP never deletes audit records. Records past the configured retention are
-- archived by the operator (deployment/audit-archive.sh, as the schema owner); each archive leaves an
-- anchor here with the sequence number and hash of its last record, so the hash chain of the records
-- that remain still verifies (FR-AUD-003).
CREATE TABLE audit_chain_anchor (
    seq             BIGINT PRIMARY KEY CHECK (seq > 0),
    hash            BYTEA NOT NULL CHECK (length(hash) = 32),
    first_seq       BIGINT NOT NULL CHECK (first_seq > 0 AND first_seq <= seq),
    records         BIGINT NOT NULL CHECK (records > 0),
    oldest_at       TIMESTAMPTZ NOT NULL,
    newest_at       TIMESTAMPTZ NOT NULL,
    archive_name    TEXT NOT NULL CHECK (length(archive_name) BETWEEN 1 AND 300),
    archive_sha256  TEXT NOT NULL CHECK (archive_sha256 ~ '^[0-9a-f]{64}$'),
    archived_at     TIMESTAMPTZ NOT NULL
);

CREATE TRIGGER audit_chain_anchor_append_only
    BEFORE UPDATE OR DELETE ON audit_chain_anchor
    FOR EACH ROW EXECUTE FUNCTION audit_log_reject_change();

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON audit_chain_anchor FROM ${appRole}';
        EXECUTE 'GRANT SELECT ON audit_chain_anchor TO ${appRole}';
    END IF;
END
$$;
