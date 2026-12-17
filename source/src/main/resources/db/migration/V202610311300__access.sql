-- Access: capability registry and grants (SDD 12.2, 5.3; FR-PRM-001..005).
-- A new agent type adds a row here (and a constant in the Capability enum); no schema change.
CREATE TABLE capabilities (
    id        SMALLINT PRIMARY KEY,
    key       TEXT NOT NULL UNIQUE CHECK (key ~ '^[A-Z][A-Z_]{1,40}$'),
    label     TEXT NOT NULL,
    built_in  BOOLEAN NOT NULL DEFAULT TRUE
);

INSERT INTO capabilities (id, key, label) VALUES
    (1, 'ARCHITECT',       'Architect'),
    (2, 'DEVELOPER',       'Developer'),
    (3, 'TESTER',          'Tester'),
    (4, 'SECURITY_TESTER', 'Security Tester'),
    (5, 'DOCUMENTATION',   'Documentation');

CREATE TABLE user_capabilities (
    user_id        UUID NOT NULL REFERENCES users (id),
    capability_id  SMALLINT NOT NULL REFERENCES capabilities (id),
    granted_by     UUID NOT NULL REFERENCES users (id),
    granted_at     TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_user_capabilities UNIQUE (user_id, capability_id)
);
CREATE INDEX ix_user_capabilities_capability ON user_capabilities (capability_id);

-- Users are never hard-deleted (FR-USR-012): the application role loses DELETE and a trigger
-- rejects deletes by anyone else.
CREATE FUNCTION users_reject_delete() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'users are never deleted; deactivate the account instead'
        USING ERRCODE = 'insufficient_privilege';
END
$$;
CREATE TRIGGER users_no_delete BEFORE DELETE ON users
    FOR EACH ROW EXECUTE FUNCTION users_reject_delete();

-- Registry rows are reference data.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE DELETE, TRUNCATE ON users FROM ${appRole}';
        EXECUTE 'REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON capabilities FROM ${appRole}';
    END IF;
END
$$;

-- The first-run token is stored as an Argon2id hash (SDD 5.1), which is text, not 32 bytes.
ALTER TABLE bootstrap_state ALTER COLUMN token_hash TYPE TEXT USING NULL;
