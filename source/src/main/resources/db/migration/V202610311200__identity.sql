-- Identity: users, MFA, password reset, first-run bootstrap, sessions (SRS FR-AUTH, FR-USR-001..003).
CREATE TABLE users (
    id                    UUID PRIMARY KEY,
    username              TEXT NOT NULL CHECK (username ~ '^[A-Za-z0-9._-]{3,64}$'),
    email                 TEXT NOT NULL CHECK (length(email) BETWEEN 3 AND 254 AND position('@' IN email) > 1),
    display_name          TEXT NOT NULL CHECK (length(display_name) BETWEEN 1 AND 120),
    role                  TEXT NOT NULL CHECK (role IN ('ADMIN', 'USER')),
    status                TEXT NOT NULL CHECK (status IN ('ACTIVE', 'DISABLED')),
    password_hash         TEXT NOT NULL,
    must_change_password  BOOLEAN NOT NULL DEFAULT FALSE,
    failed_login_count    INT NOT NULL DEFAULT 0 CHECK (failed_login_count >= 0),
    locked_until          TIMESTAMPTZ,
    admin_locked          BOOLEAN NOT NULL DEFAULT FALSE,
    mfa_enabled           BOOLEAN NOT NULL DEFAULT FALSE,
    mfa_required          BOOLEAN NOT NULL DEFAULT FALSE,
    last_login_at         TIMESTAMPTZ,
    password_changed_at   TIMESTAMPTZ NOT NULL,
    created_at            TIMESTAMPTZ NOT NULL,
    updated_at            TIMESTAMPTZ NOT NULL,
    version               BIGINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_users_username ON users (lower(username));
CREATE UNIQUE INDEX ux_users_email ON users (lower(email));
CREATE INDEX ix_users_role_status ON users (role, status);

CREATE TABLE user_mfa (
    user_id                    UUID PRIMARY KEY REFERENCES users (id),
    secret_ciphertext          TEXT,
    pending_secret_ciphertext  TEXT,
    recovery_code_hashes       TEXT[] NOT NULL DEFAULT '{}',
    last_used_step             BIGINT NOT NULL DEFAULT 0,
    enrolled_at                TIMESTAMPTZ,
    updated_at                 TIMESTAMPTZ NOT NULL
);

CREATE TABLE password_reset_tokens (
    id          UUID PRIMARY KEY,
    user_id     UUID NOT NULL REFERENCES users (id),
    token_hash  BYTEA NOT NULL UNIQUE CHECK (length(token_hash) = 32),
    expires_at  TIMESTAMPTZ NOT NULL,
    used_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_password_reset_tokens_user ON password_reset_tokens (user_id);

CREATE TABLE bootstrap_state (
    id          SMALLINT PRIMARY KEY CHECK (id = 1),
    status      TEXT NOT NULL CHECK (status IN ('OPEN', 'CLOSED')),
    token_hash  BYTEA,
    expires_at  TIMESTAMPTZ,
    closed_at   TIMESTAMPTZ,
    updated_at  TIMESTAMPTZ NOT NULL
);

-- Spring Session JDBC schema for PostgreSQL (spring-session-jdbc 4.1), managed by Flyway.
CREATE TABLE spring_session (
    primary_id             CHAR(36) NOT NULL,
    session_id             CHAR(36) NOT NULL,
    creation_time          BIGINT NOT NULL,
    last_access_time       BIGINT NOT NULL,
    max_inactive_interval  INT NOT NULL,
    expiry_time            BIGINT NOT NULL,
    principal_name         VARCHAR(100),
    CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);
CREATE UNIQUE INDEX spring_session_ix1 ON spring_session (session_id);
CREATE INDEX spring_session_ix2 ON spring_session (expiry_time);
CREATE INDEX spring_session_ix3 ON spring_session (principal_name);

CREATE TABLE spring_session_attributes (
    session_primary_id  CHAR(36) NOT NULL,
    attribute_name      VARCHAR(200) NOT NULL,
    attribute_bytes     BYTEA NOT NULL,
    CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id)
        REFERENCES spring_session (primary_id) ON DELETE CASCADE
);
