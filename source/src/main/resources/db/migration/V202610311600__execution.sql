-- Execution: admin-registered sandbox images and sandbox runs with their evidence
-- (SDD 9, 12.2; FR-EXE-004..011, ERR-08).
CREATE TABLE sandbox_images (
    id             UUID PRIMARY KEY,
    name           TEXT NOT NULL UNIQUE CHECK (name ~ '^[a-z][a-z0-9-]{1,40}$'),
    reference      TEXT NOT NULL CHECK (length(reference) BETWEEN 1 AND 300),
    digest         TEXT NOT NULL UNIQUE CHECK (digest ~ '^sha256:[0-9a-f]{64}$'),
    purpose        TEXT NOT NULL CHECK (purpose IN ('BUILD','TEST','RUNTIME','PROXY','TOOL')),
    description    TEXT NOT NULL DEFAULT '' CHECK (length(description) <= 1000),
    active         BOOLEAN NOT NULL DEFAULT TRUE,
    registered_by  UUID REFERENCES users (id),
    registered_at  TIMESTAMPTZ NOT NULL
);

CREATE TABLE sandbox_runs (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    job_id            UUID REFERENCES jobs (id),
    kind              TEXT NOT NULL CHECK (kind IN ('BUILD','TEST','SANDBOX')),
    image_id          UUID NOT NULL REFERENCES sandbox_images (id),
    commands          JSONB NOT NULL,
    source_access     TEXT NOT NULL CHECK (source_access IN ('READ_ONLY','READ_WRITE')),
    network           TEXT NOT NULL CHECK (network IN ('NONE','EGRESS_PROXY')),
    requested_by      UUID REFERENCES users (id),
    status            TEXT NOT NULL CHECK (status IN ('PENDING','RUNNING','FINISHED')),
    outcome           TEXT CHECK (outcome IN ('EXITED','TIMED_OUT','LIMIT_EXCEEDED','CANCELLED','INFRASTRUCTURE_ERROR')),
    exit_code         INT,
    started_at        TIMESTAMPTZ,
    finished_at       TIMESTAMPTZ,
    duration_ms       BIGINT,
    peak_memory_bytes BIGINT,
    detail            TEXT,
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_sandbox_runs_finished CHECK ((status = 'FINISHED') = (outcome IS NOT NULL))
);
CREATE INDEX ix_sandbox_runs_project ON sandbox_runs (project_id, created_at DESC);

CREATE TABLE run_evidence (
    run_id        UUID NOT NULL REFERENCES sandbox_runs (id) ON DELETE CASCADE,
    kind          TEXT NOT NULL CHECK (kind IN ('LOG','REPORT','RESULT')),
    name          TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 500),
    storage_path  TEXT NOT NULL,
    sha256        TEXT NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    size_bytes    BIGINT NOT NULL CHECK (size_bytes >= 0),
    created_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (run_id, name)
);

-- Evidence rows are written once.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE ON run_evidence FROM ${appRole}';
    END IF;
END
$$;
