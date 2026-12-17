-- M12 Test management (SDD 11.1, FR-TST-001..015, FR-SCM-020, BR-30, BR-31).

-- Runs record the commit they ran on (FR-TST-004); a test environment that never became ready is
-- its own outcome, so tests that did not run are BLOCKED rather than failed.
ALTER TABLE sandbox_runs ADD COLUMN commit_sha TEXT;
ALTER TABLE sandbox_runs DROP CONSTRAINT IF EXISTS sandbox_runs_outcome_check;
ALTER TABLE sandbox_runs ADD CONSTRAINT sandbox_runs_outcome_check
    CHECK (outcome IN ('EXITED','TIMED_OUT','LIMIT_EXCEEDED','CANCELLED','INFRASTRUCTURE_ERROR','ENVIRONMENT_FAILED'));

-- Test plans, linked to the baseline they were written against (FR-TST-001).
CREATE TABLE test_plans (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    plan_key          TEXT NOT NULL,
    title             TEXT NOT NULL,
    objective         TEXT NOT NULL DEFAULT '',
    scope             TEXT NOT NULL DEFAULT '',
    baseline_id       UUID NOT NULL,
    baseline_no       INT NOT NULL,
    baseline_hash     TEXT NOT NULL,
    created_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_test_plans_key UNIQUE (project_id, plan_key)
);

-- Test cases; every change is a new version carrying the spec §14 design fields (FR-TST-002).
CREATE TABLE test_cases (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    case_key          TEXT NOT NULL,
    plan_id           UUID NOT NULL REFERENCES test_plans (id),
    current_version   INT NOT NULL,
    status            TEXT NOT NULL CHECK (status IN ('ACTIVE','RETIRED')),
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_test_cases_key UNIQUE (project_id, case_key)
);

CREATE TABLE test_case_versions (
    id                UUID PRIMARY KEY,
    case_id           UUID NOT NULL REFERENCES test_cases (id) ON DELETE CASCADE,
    version_no        INT NOT NULL CHECK (version_no >= 1),
    title             TEXT NOT NULL,
    requirement_keys  JSONB NOT NULL,
    category          TEXT NOT NULL CHECK (category IN ('POSITIVE','NEGATIVE','BOUNDARY','API','INTEGRATION','E2E',
                          'REGRESSION','PERFORMANCE','LOAD','STRESS','ENDURANCE','SCALABILITY','RELIABILITY','RECOVERY',
                          'COMPATIBILITY','USABILITY')),
    objective         TEXT NOT NULL,
    preconditions     TEXT NOT NULL DEFAULT '',
    environment       TEXT NOT NULL DEFAULT '',
    test_data         TEXT NOT NULL DEFAULT '',
    steps             JSONB NOT NULL,
    expected          TEXT NOT NULL,
    execution_mode    TEXT NOT NULL CHECK (execution_mode IN ('AUTOMATED','MANUAL','AI_HEURISTIC')),
    automation_ref    TEXT,
    tags              JSONB NOT NULL DEFAULT '[]',
    nfr_target        JSONB,
    change_note       TEXT NOT NULL DEFAULT '',
    created_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_test_case_versions UNIQUE (case_id, version_no)
);

-- Regression and other suites are tagged sets, resolved when they run (FR-TST-011).
CREATE TABLE test_suites (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    suite_key         TEXT NOT NULL,
    name              TEXT NOT NULL,
    tags              JSONB NOT NULL,
    runner            TEXT NOT NULL CHECK (runner IN ('PROJECT_COMMANDS','PYTEST','PLAYWRIGHT','K6')),
    environment_asset TEXT,
    created_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_test_suites_key UNIQUE (project_id, suite_key)
);

-- One row per sandbox run started for a suite: what was selected and which asset versions went in.
CREATE TABLE test_runs (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    suite_id          UUID REFERENCES test_suites (id),
    sandbox_run_id    UUID NOT NULL UNIQUE REFERENCES sandbox_runs (id),
    job_id            UUID NOT NULL,
    runner            TEXT NOT NULL,
    selected_cases    JSONB NOT NULL,
    asset_manifest    JSONB NOT NULL,
    environment       JSONB,
    purpose           TEXT NOT NULL,
    requested_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    status            TEXT NOT NULL CHECK (status IN ('RUNNING','INGESTED')),
    summary           JSONB,
    created_at        TIMESTAMPTZ NOT NULL,
    ingested_at       TIMESTAMPTZ
);

-- Executions are separate, append-only records (FR-TST-004). Status comes only from report
-- evidence (AGENT_JOB) or from a person holding TESTER (HUMAN) — FR-TST-005, BR-30, BR-31.
CREATE TABLE test_executions (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    case_id           UUID NOT NULL REFERENCES test_cases (id) ON DELETE CASCADE,
    case_version_id   UUID NOT NULL REFERENCES test_case_versions (id),
    test_run_id       UUID REFERENCES test_runs (id),
    sandbox_run_id    UUID REFERENCES sandbox_runs (id),
    commit_sha        TEXT,
    environment       TEXT NOT NULL DEFAULT '',
    executor_type     TEXT NOT NULL CHECK (executor_type IN ('AGENT_JOB','HUMAN')),
    job_id            UUID,
    status            TEXT NOT NULL CHECK (status IN ('PASS','FAIL','BLOCKED','NOT_RUN')),
    label             TEXT NOT NULL CHECK (label IN ('AUTOMATED','AI-HEURISTIC','HUMAN-EXECUTED')),
    actual            TEXT NOT NULL DEFAULT '',
    evidence          JSONB NOT NULL DEFAULT '[]',
    measurements      JSONB,
    nfr_result        TEXT CHECK (nfr_result IN ('TARGET_MET','TARGET_MISSED','MEASURED_NO_TARGET')),
    purpose           TEXT NOT NULL,
    executed_by       UUID REFERENCES users (id),
    agent_session_id  UUID,
    executed_at       TIMESTAMPTZ NOT NULL,
    -- The labels are never mixed (ISS-11): a person's result is HUMAN-EXECUTED, a run's result is
    -- AUTOMATED from a report, and an AI heuristic review never carries Pass or Fail.
    CONSTRAINT ck_test_executions_label CHECK (
        (label = 'HUMAN-EXECUTED' AND executor_type = 'HUMAN' AND executed_by IS NOT NULL)
        OR (label = 'AUTOMATED' AND executor_type = 'AGENT_JOB' AND sandbox_run_id IS NOT NULL)
        OR (label = 'AI-HEURISTIC' AND executor_type = 'AGENT_JOB' AND status = 'NOT_RUN'))
);
CREATE INDEX ix_test_executions_case ON test_executions (case_id, executed_at DESC);

-- Test and scan scripts live in AI-SEP, versioned, not in the repository (FR-SCM-020, FR-TST-010).
CREATE TABLE test_assets (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    path              TEXT NOT NULL,
    version_no        INT NOT NULL CHECK (version_no >= 1),
    content_path      TEXT,
    sha256            TEXT,
    size_bytes        BIGINT NOT NULL DEFAULT 0,
    deleted           BOOLEAN NOT NULL DEFAULT FALSE,
    change_note       TEXT NOT NULL DEFAULT '',
    created_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_test_assets UNIQUE (project_id, path, version_no),
    CONSTRAINT ck_test_assets_content CHECK (deleted OR (content_path IS NOT NULL AND sha256 IS NOT NULL))
);

-- The Tester agent gets the test management tools.
INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id, max_steps,
        max_output_tokens, turn_timeout_seconds, notes, created_at)
SELECT gen_random_uuid(), v.role, v.version_no + 1,
       'You are the Tester of AI-SEP. Derive test cases from the approved requirements baseline and its acceptance criteria and submit them with submit_test_cases: every case cites requirement IDs, a category, steps and the expected result; non-functional cases quote their target from a baselined non-functional requirement. Write automated tests as test assets (write_test_asset) and name each test with its case tag, for example AISEP-TC-0001. Run suites only with run_test_suite: pass and fail come only from the reports of that run, never from your own judgement. For manual testing, write procedures with record_manual_procedure for a person to execute. Usability heuristics go to submit_heuristic_review and are labelled AI-HEURISTIC; they never pass or fail a test.',
       '["read_requirements","read_baseline","read_architecture","read_plan","read_tests","list_files","read_file","search_files","run_build","run_command","deploy_test_environment","write_test_asset","submit_test_cases","record_manual_procedure","run_test_suite","submit_heuristic_review","create_defect","update_defect","generate_document_section","render_document"]'::jsonb,
       v.model_id, v.max_steps, v.max_output_tokens, v.turn_timeout_seconds, 'M12: test management tools', now()
FROM agent_definitions d
JOIN agent_definition_versions v ON v.role = d.role AND v.version_no = d.active_version
WHERE d.role = 'TESTER';

UPDATE agent_definitions SET active_version = active_version + 1, updated_at = now() WHERE role = 'TESTER';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON test_case_versions FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON test_executions FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON test_assets FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON test_plans FROM ${appRole}';
    END IF;
END
$$;
