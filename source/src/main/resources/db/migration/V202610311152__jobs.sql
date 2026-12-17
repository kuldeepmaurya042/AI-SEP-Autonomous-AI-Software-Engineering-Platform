-- Jobs: durable queue with leases, idempotency and step journal (SDD 7.1, ADR-08).
CREATE TABLE jobs (
    id                 UUID PRIMARY KEY,
    type               TEXT NOT NULL,
    concurrency_class  TEXT NOT NULL CHECK (concurrency_class IN
                         ('AGENT_SESSION','BUILD','TEST','SCAN','PARSE','RENDER','GIT','SYSTEM')),
    project_id         UUID,
    requested_by       UUID,
    parent_job_id      UUID REFERENCES jobs (id),
    idempotency_key    TEXT,
    status             TEXT NOT NULL CHECK (status IN
                         ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED','CANCELLED_PERMISSION',
                          'PAUSED_BUDGET','PAUSED_APPROVAL','PAUSED_BLOCKED')),
    priority           INT NOT NULL DEFAULT 100,
    run_after          TIMESTAMPTZ NOT NULL,
    lease_owner        TEXT,
    lease_until        TIMESTAMPTZ,
    attempt            INT NOT NULL DEFAULT 0 CHECK (attempt >= 0),
    max_attempts       INT NOT NULL DEFAULT 3 CHECK (max_attempts BETWEEN 1 AND 20),
    cancel_requested   BOOLEAN NOT NULL DEFAULT FALSE,
    payload            JSONB NOT NULL DEFAULT '{}'::jsonb,
    result             JSONB,
    status_reason      TEXT,
    error_code         TEXT,
    error_message      TEXT,
    correlation_id     TEXT NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL,
    started_at         TIMESTAMPTZ,
    finished_at        TIMESTAMPTZ,
    updated_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_jobs_lease CHECK ((status = 'RUNNING') = (lease_owner IS NOT NULL))
);

CREATE UNIQUE INDEX ux_jobs_idempotency ON jobs (requested_by, idempotency_key) NULLS NOT DISTINCT
    WHERE idempotency_key IS NOT NULL;
CREATE INDEX ix_jobs_claim ON jobs (concurrency_class, status, run_after, priority, created_at);
CREATE INDEX ix_jobs_project ON jobs (project_id, created_at DESC);
CREATE INDEX ix_jobs_parent ON jobs (parent_job_id);
CREATE INDEX ix_jobs_running_lease ON jobs (lease_until) WHERE status = 'RUNNING';

CREATE TABLE job_attempts (
    job_id         UUID NOT NULL REFERENCES jobs (id),
    attempt        INT NOT NULL,
    worker         TEXT NOT NULL,
    started_at     TIMESTAMPTZ NOT NULL,
    finished_at    TIMESTAMPTZ NOT NULL,
    outcome        TEXT NOT NULL,
    error_message  TEXT,
    PRIMARY KEY (job_id, attempt)
);

CREATE TABLE job_steps (
    job_id        UUID NOT NULL REFERENCES jobs (id),
    step_key      TEXT NOT NULL,
    status        TEXT NOT NULL CHECK (status IN ('STARTED', 'COMPLETED')),
    external_ref  TEXT,
    updated_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (job_id, step_key)
);

CREATE TABLE job_events (
    id          BIGSERIAL PRIMARY KEY,
    job_id      UUID NOT NULL REFERENCES jobs (id),
    project_id  UUID,
    user_id     UUID,
    event_type  TEXT NOT NULL,
    payload     JSONB NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_job_events_job ON job_events (job_id, id);
CREATE INDEX ix_job_events_project ON job_events (project_id, id);

-- Wake workers as soon as a job becomes runnable.
CREATE FUNCTION jobs_notify_queued() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = 'QUEUED' THEN
        PERFORM pg_notify('aisep_jobs', NEW.concurrency_class);
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER jobs_notify_queued
    AFTER INSERT OR UPDATE OF status ON jobs
    FOR EACH ROW EXECUTE FUNCTION jobs_notify_queued();
