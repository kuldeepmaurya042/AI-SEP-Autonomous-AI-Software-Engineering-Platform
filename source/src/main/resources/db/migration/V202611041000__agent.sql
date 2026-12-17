-- M8 Agent runtime: sessions, the persisted conversation and every tool call (SDD 6.3, data model).

CREATE TABLE agent_sessions (
    id                  UUID PRIMARY KEY,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    task_id             UUID,
    role                TEXT NOT NULL CHECK (role IN ('ORCHESTRATOR','REQUIREMENTS_ANALYST','ARCHITECT','DEVELOPER',
                            'TESTER','SECURITY_TESTER','DOCUMENTATION')),
    definition_version  INT NOT NULL,
    model_id            TEXT,
    requested_by        UUID NOT NULL REFERENCES users (id),
    job_id              UUID REFERENCES jobs (id) ON DELETE SET NULL,
    goal                TEXT NOT NULL,
    status              TEXT NOT NULL CHECK (status IN ('QUEUED','RUNNING','COMPLETED','FAILED','CANCELLED',
                            'CANCELLED_PERMISSION','PAUSED_BUDGET','BLOCKED_OPT_IN','STEP_LIMIT')),
    step_count          INT NOT NULL DEFAULT 0,
    content_scopes      JSONB NOT NULL DEFAULT '[]',
    detail              TEXT,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    finished_at         TIMESTAMPTZ
);
CREATE INDEX ix_agent_sessions_project ON agent_sessions (project_id, created_at DESC);
CREATE INDEX ix_agent_sessions_job ON agent_sessions (job_id);

-- The conversation in provider-neutral blocks, in order (FR-AI-007).
CREATE TABLE agent_messages (
    id               UUID PRIMARY KEY,
    session_id       UUID NOT NULL REFERENCES agent_sessions (id) ON DELETE CASCADE,
    seq              INT NOT NULL CHECK (seq >= 1),
    role             TEXT NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    content          JSONB NOT NULL,
    summary_of_range INT4RANGE,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_agent_messages UNIQUE (session_id, seq)
);

-- Every tool call the model made, with the guard's decision and the result (FR-AI-009, -010).
CREATE TABLE agent_tool_calls (
    id             UUID PRIMARY KEY,
    session_id     UUID NOT NULL REFERENCES agent_sessions (id) ON DELETE CASCADE,
    message_id     UUID NOT NULL REFERENCES agent_messages (id) ON DELETE CASCADE,
    tool_call_id   TEXT NOT NULL,
    tool_key       TEXT NOT NULL,
    input          JSONB NOT NULL,
    decision       TEXT NOT NULL CHECK (decision IN ('ALLOWED','DENIED')),
    deny_reason    TEXT,
    result         JSONB,
    is_error       BOOLEAN NOT NULL DEFAULT FALSE,
    child_job_id   UUID REFERENCES jobs (id) ON DELETE SET NULL,
    created_at     TIMESTAMPTZ NOT NULL,
    finished_at    TIMESTAMPTZ,
    CONSTRAINT ux_agent_tool_calls UNIQUE (session_id, tool_call_id)
);

-- The conversation is a record of what was sent and received: never rewritten.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE ON agent_messages FROM ${appRole}';
    END IF;
END
$$;
