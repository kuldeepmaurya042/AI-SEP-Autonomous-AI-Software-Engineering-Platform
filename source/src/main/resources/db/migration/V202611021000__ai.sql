-- M7 AI provider: approved models, prices, agent definitions, usage, budgets (SDD 6.2, 6.7).

-- The admin's approved model list (FR-AI-005). Model identifiers are data, never code constants.
CREATE TABLE ai_models (
    model_id            TEXT PRIMARY KEY CHECK (model_id ~ '^[A-Za-z0-9][A-Za-z0-9._:@-]{0,127}$'),
    display_name        TEXT NOT NULL,
    context_window      INT CHECK (context_window > 0),
    max_output_tokens   INT CHECK (max_output_tokens > 0),
    active              BOOLEAN NOT NULL DEFAULT TRUE,
    validated_at        TIMESTAMPTZ,
    validation_detail   TEXT,
    created_by          UUID NOT NULL REFERENCES users (id),
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

-- Prices per million tokens with effective-from dates (FR-AIU-002). Rows are never changed; a new
-- row with a later date supersedes the previous one.
CREATE TABLE model_prices (
    id                    UUID PRIMARY KEY,
    model_id              TEXT NOT NULL REFERENCES ai_models (model_id),
    currency              TEXT NOT NULL DEFAULT 'USD' CHECK (currency ~ '^[A-Z]{3}$'),
    input_per_mtok        NUMERIC(14,6) NOT NULL CHECK (input_per_mtok >= 0),
    output_per_mtok       NUMERIC(14,6) NOT NULL CHECK (output_per_mtok >= 0),
    cache_write_per_mtok  NUMERIC(14,6) NOT NULL CHECK (cache_write_per_mtok >= 0),
    cache_read_per_mtok   NUMERIC(14,6) NOT NULL CHECK (cache_read_per_mtok >= 0),
    effective_from        TIMESTAMPTZ NOT NULL,
    created_by            UUID NOT NULL REFERENCES users (id),
    created_at            TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_model_prices UNIQUE (model_id, effective_from)
);

-- Agent definitions with immutable versions (FR-AI-003, -004).
CREATE TABLE agent_definitions (
    role            TEXT PRIMARY KEY CHECK (role IN ('ORCHESTRATOR','REQUIREMENTS_ANALYST','ARCHITECT','DEVELOPER',
                        'TESTER','SECURITY_TESTER','DOCUMENTATION')),
    display_name    TEXT NOT NULL,
    active_version  INT NOT NULL,
    updated_by      UUID REFERENCES users (id),
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE agent_definition_versions (
    id                    UUID PRIMARY KEY,
    role                  TEXT NOT NULL REFERENCES agent_definitions (role),
    version_no            INT NOT NULL CHECK (version_no >= 1),
    system_prompt         TEXT NOT NULL,
    allowed_tools         JSONB NOT NULL,
    model_id              TEXT REFERENCES ai_models (model_id),
    max_steps             INT NOT NULL CHECK (max_steps BETWEEN 1 AND 500),
    max_output_tokens     INT NOT NULL CHECK (max_output_tokens BETWEEN 1 AND 1000000),
    turn_timeout_seconds  INT NOT NULL CHECK (turn_timeout_seconds BETWEEN 10 AND 3600),
    notes                 TEXT NOT NULL DEFAULT '',
    created_by            UUID REFERENCES users (id),
    created_at            TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_agent_definition_versions UNIQUE (role, version_no)
);

-- One row per provider call that reported usage (FR-AI-014, FR-AIU-001). Insert-only.
CREATE TABLE ai_usage_records (
    id                  UUID PRIMARY KEY,
    occurred_at         TIMESTAMPTZ NOT NULL,
    user_id             UUID NOT NULL REFERENCES users (id),
    project_id          UUID REFERENCES projects (id) ON DELETE SET NULL,
    job_id              UUID,
    agent_role          TEXT NOT NULL,
    model_id            TEXT NOT NULL,
    input_tokens        BIGINT NOT NULL CHECK (input_tokens >= 0),
    output_tokens       BIGINT NOT NULL CHECK (output_tokens >= 0),
    cache_write_tokens  BIGINT NOT NULL CHECK (cache_write_tokens >= 0),
    cache_read_tokens   BIGINT NOT NULL CHECK (cache_read_tokens >= 0),
    cost                NUMERIC(16,6) NOT NULL CHECK (cost >= 0),
    currency            TEXT NOT NULL,
    price_id            UUID REFERENCES model_prices (id),
    provider_request_id TEXT,
    outcome             TEXT NOT NULL CHECK (outcome IN ('COMPLETED','FAILED','CANCELLED'))
);
CREATE INDEX ix_ai_usage_user_time ON ai_usage_records (user_id, occurred_at);
CREATE INDEX ix_ai_usage_project_time ON ai_usage_records (project_id, occurred_at);
CREATE INDEX ix_ai_usage_time ON ai_usage_records (occurred_at);

-- Monthly budgets per user and per project (FR-AIU-003).
CREATE TABLE ai_budgets (
    scope           TEXT NOT NULL CHECK (scope IN ('USER','PROJECT')),
    subject_id      UUID NOT NULL,
    monthly_limit   NUMERIC(14,2) NOT NULL CHECK (monthly_limit >= 0),
    warn_percent    INT NOT NULL DEFAULT 80 CHECK (warn_percent BETWEEN 1 AND 99),
    updated_by      UUID NOT NULL REFERENCES users (id),
    updated_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (scope, subject_id)
);

-- Worst-case cost held for a call in flight; counted as spend until settled (FR-AIU-004).
CREATE TABLE ai_budget_reservations (
    id          UUID PRIMARY KEY,
    user_id     UUID NOT NULL REFERENCES users (id),
    project_id  UUID REFERENCES projects (id) ON DELETE CASCADE,
    amount      NUMERIC(16,6) NOT NULL CHECK (amount >= 0),
    created_at  TIMESTAMPTZ NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_ai_reservations_user ON ai_budget_reservations (user_id);
CREATE INDEX ix_ai_reservations_project ON ai_budget_reservations (project_id);

-- A threshold crossing is announced once per budget and month (FR-AIU-005).
CREATE TABLE ai_budget_alerts (
    scope       TEXT NOT NULL,
    subject_id  UUID NOT NULL,
    period      CHAR(7) NOT NULL,
    level       INT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (scope, subject_id, period, level)
);

-- Version 1 of each agent definition. No model is assigned: an administrator approves a model and
-- publishes a version that uses it before any agent can run (FR-AI-005).
INSERT INTO agent_definitions (role, display_name, active_version, updated_at) VALUES
    ('ORCHESTRATOR', 'Orchestrator', 1, now()),
    ('REQUIREMENTS_ANALYST', 'Requirements Analyst', 1, now()),
    ('ARCHITECT', 'Architect', 1, now()),
    ('DEVELOPER', 'Developer', 1, now()),
    ('TESTER', 'Tester', 1, now()),
    ('SECURITY_TESTER', 'Security Tester', 1, now()),
    ('DOCUMENTATION', 'Documentation', 1, now());

INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id, max_steps,
        max_output_tokens, turn_timeout_seconds, notes, created_at) VALUES
('6f0c3c35-1b7e-4a52-9a0e-000000000001', 'ORCHESTRATOR', 1,
'You are the Orchestrator of AI-SEP, a software engineering platform. You plan work for a software project and delegate tasks to specialist agents. You never write code, tests or documents yourself. Propose plans with propose_plan, hand tasks to agents with delegate_task, and ask for human approval with request_checkpoint when the project''s checkpoints require it. Respect the project''s baseline, target scope and limits given in the task block. Plans are validated by the platform; a plan that skips a checkpoint or exceeds a limit is rejected.',
'["read_requirements","read_baseline","propose_plan","delegate_task","request_checkpoint"]', NULL, 40, 8000, 300,
'Seeded version 1', now()),
('6f0c3c35-1b7e-4a52-9a0e-000000000002', 'REQUIREMENTS_ANALYST', 1,
'You are the Requirements Analyst of AI-SEP. You read the project''s requirement documents and turn them into atomic, testable requirements with source references. Find gaps, ambiguities, conflicts and missing non-functional requirements, and ask clarification questions instead of guessing. Every requirement you submit must cite the document, version and location it came from, or be marked as derived from a clarification answer. Deliver results only through the submit tools.',
'["read_requirements","read_baseline","submit_extracted_requirements","submit_questionnaire","submit_followups","submit_registers","submit_baseline_draft"]',
NULL, 60, 16000, 600, 'Seeded version 1', now()),
('6f0c3c35-1b7e-4a52-9a0e-000000000003', 'ARCHITECT', 1,
'You are the Architect of AI-SEP. You design the architecture for the approved requirements baseline: components, interfaces, data, deployment and the decisions behind them, each traced to requirement IDs. Read the source with the file tools when it exists. Record decisions as ADRs and deliver results only through the submit tools.',
'["read_requirements","read_baseline","list_files","read_file","search_files","submit_architecture","submit_adr","submit_diagram","generate_document_section","render_document"]',
NULL, 60, 16000, 600, 'Seeded version 1', now()),
('6f0c3c35-1b7e-4a52-9a0e-000000000004', 'DEVELOPER', 1,
'You are the Developer of AI-SEP. You implement the approved design in small, reviewable changes on a feature branch. Read before you write, keep changes traced to requirement IDs, run the build after changing code, and fix what fails. Build and test results come only from the platform''s runs, never from your own statements. You may set a defect to FIXED but never close it.',
'["read_requirements","read_baseline","list_files","read_file","search_files","write_file","edit_file","delete_file","commit_changes","open_pull_request","run_build","run_command","submit_implementation_plan","create_defect","update_defect"]',
NULL, 120, 16000, 600, 'Seeded version 1', now()),
('6f0c3c35-1b7e-4a52-9a0e-000000000005', 'TESTER', 1,
'You are the Tester of AI-SEP. You derive test cases from the requirements baseline, write automated tests and manual procedures, run the suites in the sandbox and raise defects with evidence. A test passes only when the platform''s run says so. Trace every test case to requirement IDs.',
'["read_requirements","read_baseline","list_files","read_file","search_files","run_build","run_command","deploy_test_environment","write_test_asset","submit_test_cases","run_test_suite","record_manual_procedure","create_defect","update_defect","generate_document_section","render_document"]',
NULL, 120, 16000, 600, 'Seeded version 1', now()),
('6f0c3c35-1b7e-4a52-9a0e-000000000006', 'SECURITY_TESTER', 1,
'You are the Security Tester of AI-SEP. You build a threat model, review code for vulnerabilities and run security scans only against the project''s sandboxed test environment. Never target any other system. Report findings with evidence and severity; findings come from scans and your review, never from assumptions.',
'["read_requirements","read_baseline","list_files","read_file","search_files","run_build","run_command","deploy_test_environment","submit_threat_model","run_scan","submit_review_finding","create_defect","update_defect","generate_document_section","render_document"]',
NULL, 100, 16000, 600, 'Seeded version 1', now()),
('6f0c3c35-1b7e-4a52-9a0e-000000000007', 'DOCUMENTATION', 1,
'You are the Documentation agent of AI-SEP. You write user, administrator and technical documentation from the baseline, the architecture and the source. State only what the sources support and cite them.',
'["read_requirements","read_baseline","list_files","read_file","search_files","generate_document_section","render_document"]',
NULL, 60, 16000, 600, 'Seeded version 1', now());

-- Usage, prices and definition versions are records: never rewritten by the application.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON ai_usage_records FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON model_prices FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON agent_definition_versions FROM ${appRole}';
    END IF;
END
$$;
