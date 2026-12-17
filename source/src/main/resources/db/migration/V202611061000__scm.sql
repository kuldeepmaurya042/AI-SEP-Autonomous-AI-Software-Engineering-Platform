-- M10 Source control (SRS FR-SCM-001..016; SDD 8, ADR-09).

-- The one repository a project is linked to (FR-SCM-007). Credentials are sealed with AES-256-GCM
-- bound to "scm_repositories:<project id>" and never leave the server (FR-SCM-008).
CREATE TABLE scm_repositories (
    project_id          UUID PRIMARY KEY REFERENCES projects (id) ON DELETE CASCADE,
    provider            TEXT NOT NULL CHECK (provider IN ('LOCAL','GITHUB','GITLAB')),
    base_url            TEXT,
    auth_type           TEXT NOT NULL CHECK (auth_type IN ('NONE','GITHUB_APP','GITHUB_PAT','GITLAB_TOKEN')),
    app_id              TEXT,
    installation_id     TEXT,
    credential_sealed   TEXT,
    credential_hint     TEXT,
    connection_status   TEXT NOT NULL CHECK (connection_status IN ('UNVERIFIED','VALID','INVALID')),
    connection_error    TEXT,
    validated_at        TIMESTAMPTZ,
    repo_ref            TEXT,
    repo_name           TEXT,
    clone_url           TEXT,
    web_url             TEXT,
    default_branch      TEXT,
    sync_status         TEXT NOT NULL CHECK (sync_status IN ('NOT_SYNCED','SYNCING','READY','FAILED')),
    sync_error          TEXT,
    synced_at           TIMESTAMPTZ,
    head_sha            TEXT,
    created_by          UUID NOT NULL REFERENCES users (id),
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    version             BIGINT NOT NULL DEFAULT 0
);

-- Pull/merge requests opened by AI-SEP (FR-SCM-012).
CREATE TABLE scm_pull_requests (
    id              UUID PRIMARY KEY,
    project_id      UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    provider        TEXT NOT NULL,
    number          BIGINT NOT NULL,
    url             TEXT NOT NULL,
    title           TEXT NOT NULL,
    source_branch   TEXT NOT NULL,
    target_branch   TEXT NOT NULL,
    head_sha        TEXT NOT NULL,
    created_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    created_at      TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_scm_pull_requests_project ON scm_pull_requests (project_id, created_at DESC);

-- Repository operations as a queryable history; the audit log holds the tamper-evident copy (FR-SCM-013).
CREATE TABLE scm_operations (
    id              UUID PRIMARY KEY,
    project_id      UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    user_id         UUID NOT NULL REFERENCES users (id),
    job_id          UUID,
    operation       TEXT NOT NULL,
    branch          TEXT,
    commit_sha      TEXT,
    result          TEXT NOT NULL CHECK (result IN ('SUCCESS','DENIED','FAILURE')),
    detail          TEXT NOT NULL DEFAULT '',
    created_at      TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_scm_operations_project ON scm_operations (project_id, created_at DESC);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON scm_operations FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON scm_pull_requests FROM ${appRole}';
    END IF;
END $$;
