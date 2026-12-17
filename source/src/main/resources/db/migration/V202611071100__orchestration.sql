-- M11 Orchestration (SRS FR-ORC-001..016, BR-06, BR-22, BR-24; SDD 7, ADR-07).

-- Plans proposed by the Orchestrator and validated by the engine; the newest valid plan is active.
CREATE TABLE orchestration_plans (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    plan_version     INT NOT NULL CHECK (plan_version >= 1),
    status           TEXT NOT NULL CHECK (status IN ('ACTIVE','SUPERSEDED')),
    goal             TEXT NOT NULL,
    summary          TEXT NOT NULL,
    proposed_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_orchestration_plans UNIQUE (project_id, plan_version)
);

CREATE TABLE project_tasks (
    id                  UUID PRIMARY KEY,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    plan_id             UUID REFERENCES orchestration_plans (id) ON DELETE CASCADE,
    task_key            TEXT NOT NULL,
    kind                TEXT NOT NULL CHECK (kind IN ('WORK','PLANNING','REWORK','FIX','ASSESSMENT')),
    title               TEXT NOT NULL,
    description         TEXT NOT NULL,
    stage               TEXT NOT NULL CHECK (stage IN ('ARCHITECTURE','DEVELOPMENT','TESTING','SECURITY_REVIEW','DOCUMENTATION')),
    capability          TEXT NOT NULL,
    status              TEXT NOT NULL CHECK (status IN ('PENDING','RUNNING','DONE','FAILED','CANCELLED','SUPERSEDED')),
    requirement_keys    JSONB NOT NULL,
    assigned_session_id UUID,
    job_id              UUID,
    attempts            INT NOT NULL DEFAULT 0,
    result              TEXT,
    cycle               INT NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ NOT NULL,
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    CONSTRAINT ux_project_tasks UNIQUE (project_id, task_key)
);
CREATE INDEX ix_project_tasks_job ON project_tasks (job_id);

CREATE TABLE task_dependencies (
    task_id             UUID NOT NULL REFERENCES project_tasks (id) ON DELETE CASCADE,
    depends_on_task_id  UUID NOT NULL REFERENCES project_tasks (id) ON DELETE CASCADE,
    PRIMARY KEY (task_id, depends_on_task_id),
    CONSTRAINT ck_task_dependencies_self CHECK (task_id <> depends_on_task_id)
);

CREATE TABLE preflight_reports (
    id             UUID PRIMARY KEY,
    project_id     UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    plan_id        UUID REFERENCES orchestration_plans (id) ON DELETE CASCADE,
    stage_results  JSONB NOT NULL,
    created_by     UUID NOT NULL REFERENCES users (id),
    created_at     TIMESTAMPTZ NOT NULL,
    confirmed_by   UUID REFERENCES users (id),
    confirmed_at   TIMESTAMPTZ
);

-- The engine's state per project (one row).
CREATE TABLE execution_state (
    project_id      UUID PRIMARY KEY REFERENCES projects (id) ON DELETE CASCADE,
    status          TEXT NOT NULL CHECK (status IN ('RUNNING','PAUSED','WAITING_APPROVAL','COMPLETED')),
    started_by      UUID NOT NULL REFERENCES users (id),
    started_at      TIMESTAMPTZ NOT NULL,
    pause_reason    TEXT,
    pending_approval_id UUID,
    pending_checkpoint  TEXT,
    fix_cycles      INT NOT NULL DEFAULT 0,
    next_task_no    INT NOT NULL DEFAULT 1,
    updated_at      TIMESTAMPTZ NOT NULL
);

-- Stage statuses are recorded independently and never interchangeable (SRS 6.1, FR-ORC-006).
CREATE TABLE stage_statuses (
    project_id  UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    stage       TEXT NOT NULL,
    status      TEXT NOT NULL CHECK (status IN ('PENDING','IN_PROGRESS','COMPLETE','NOT_PERFORMED','BLOCKED')),
    reason      TEXT,
    updated_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (project_id, stage)
);

-- The Developer's implementation plan (FR-AGT-005); every submission is a new version.
CREATE TABLE implementation_plans (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    version_no       INT NOT NULL CHECK (version_no >= 1),
    summary          TEXT NOT NULL,
    items            JSONB NOT NULL,
    inputs           JSONB NOT NULL,
    created_by       UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_implementation_plans UNIQUE (project_id, version_no)
);

CREATE TABLE delivery_summaries (
    id          UUID PRIMARY KEY,
    project_id  UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    content     JSONB NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_delivery_summaries_project ON delivery_summaries (project_id, created_at DESC);

-- A session waiting for a job it started releases its worker slot (D-105).
ALTER TABLE jobs DROP CONSTRAINT jobs_status_check;
ALTER TABLE jobs ADD CONSTRAINT jobs_status_check CHECK (status IN
    ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED','CANCELLED_PERMISSION',
     'PAUSED_BUDGET','PAUSED_APPROVAL','PAUSED_BLOCKED','PAUSED_CHILD'));

-- Developer runs are developer evidence, kept apart from test-stage evidence (FR-AGT-006).
ALTER TABLE sandbox_runs ADD COLUMN purpose TEXT NOT NULL DEFAULT 'MANUAL'
    CHECK (purpose IN ('MANUAL','DEVELOPER','TEST_STAGE','SECURITY_STAGE'));
ALTER TABLE sandbox_runs ADD COLUMN agent_session_id UUID;

-- New agent definition versions that offer the M11 tools; model and limits carry over from the active version.
INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id, max_steps,
        max_output_tokens, turn_timeout_seconds, notes, created_at)
SELECT gen_random_uuid(), v.role, v.version_no + 1,
       CASE v.role
         WHEN 'ORCHESTRATOR' THEN 'You are the Orchestrator of AI-SEP. You plan the work for a software project after its requirements baseline is approved: break the target scope into tasks, one capability per task, with dependencies, and submit them with propose_plan. The platform validates the plan, runs a pre-flight check, schedules the tasks and enforces the checkpoints; you never run work yourself and never skip a checkpoint. Use read_plan to see the current plan and progress, delegate_task to ask for a ready task to start, and request_checkpoint to ask for a human review.'
         WHEN 'ARCHITECT' THEN 'You are the Architect of AI-SEP. You design the architecture for the approved requirements baseline and deliver it with submit_architecture (one call per design artifact), submit_diagram (PlantUML or Mermaid source) and submit_adr. In every artifact separate confirmed requirements, assumptions, constraints and unresolved decisions, each traced to requirement IDs. When a Developer asks for an architecture change, assess it, update the affected artifacts if justified and record your answer with resolve_architecture_change.'
         WHEN 'DEVELOPER' THEN 'You are the Developer of AI-SEP. First read the approved architecture (read_architecture) and the baseline. When asked for an implementation plan, submit it with submit_implementation_plan, every item linked to requirement IDs. Then implement in small changes on a feature branch, run the build with run_build and fix what fails; build results come only from the platform. Never change the approved architecture: if it must change, use propose_architecture_change and wait for the decision.'
       END,
       CASE v.role
         WHEN 'ORCHESTRATOR' THEN '["read_requirements","read_baseline","read_architecture","read_plan","propose_plan","delegate_task","request_checkpoint"]'::jsonb
         WHEN 'ARCHITECT' THEN '["read_requirements","read_baseline","read_architecture","list_files","read_file","search_files","submit_architecture","submit_adr","submit_diagram","resolve_architecture_change","generate_document_section","render_document"]'::jsonb
         WHEN 'DEVELOPER' THEN '["read_requirements","read_baseline","read_architecture","read_plan","list_files","read_file","search_files","write_file","edit_file","delete_file","commit_changes","open_pull_request","run_build","run_command","submit_implementation_plan","propose_architecture_change","create_defect","update_defect"]'::jsonb
       END,
       v.model_id, v.max_steps, v.max_output_tokens, v.turn_timeout_seconds, 'M11: orchestration tools', now()
FROM agent_definitions d
JOIN agent_definition_versions v ON v.role = d.role AND v.version_no = d.active_version
WHERE d.role IN ('ORCHESTRATOR','ARCHITECT','DEVELOPER');

UPDATE agent_definitions d SET active_version = active_version + 1, updated_at = now()
WHERE d.role IN ('ORCHESTRATOR','ARCHITECT','DEVELOPER');

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON implementation_plans FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON delivery_summaries FROM ${appRole}';
    END IF;
END
$$;
