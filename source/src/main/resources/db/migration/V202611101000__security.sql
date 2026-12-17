-- M14 Security testing (SDD 11.3, FR-SCN-001..009, BR-41).

-- Scan runs are a sandbox run kind of their own, authorized by the scan operations.
ALTER TABLE sandbox_runs DROP CONSTRAINT IF EXISTS sandbox_runs_kind_check;
ALTER TABLE sandbox_runs ADD CONSTRAINT sandbox_runs_kind_check CHECK (kind IN ('BUILD','TEST','SANDBOX','SCAN'));

-- A security test scope: targets, allowed tools, time window and authorization statement, confirmed by a person
-- holding SECURITY_TESTER before any scan (FR-SCN-001). One CONFIRMED scope per project; older ones are SUPERSEDED.
CREATE TABLE security_scopes (
    id                       UUID PRIMARY KEY,
    project_id               UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    version_no               INT NOT NULL,
    targets                  JSONB NOT NULL,
    tools                    JSONB NOT NULL,
    window_start             TIMESTAMPTZ NOT NULL,
    window_end               TIMESTAMPTZ NOT NULL,
    authorization_statement  TEXT NOT NULL CHECK (length(authorization_statement) BETWEEN 20 AND 5000),
    status                   TEXT NOT NULL CHECK (status IN ('DRAFT','CONFIRMED','SUPERSEDED')),
    created_by               UUID NOT NULL REFERENCES users (id),
    agent_session_id         UUID,
    confirmed_by             UUID REFERENCES users (id),
    confirmed_at             TIMESTAMPTZ,
    created_at               TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_security_scopes_version UNIQUE (project_id, version_no),
    CONSTRAINT ck_security_scopes_window CHECK (window_end > window_start),
    CONSTRAINT ck_security_scopes_confirmed CHECK ((status = 'DRAFT') = (confirmed_by IS NULL))
);
CREATE UNIQUE INDEX ux_security_scopes_confirmed ON security_scopes (project_id) WHERE status = 'CONFIRMED';

-- One scan: a tool against one target of the confirmed scope, run in the sandbox (or fetched from SonarQube).
CREATE TABLE security_scans (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    scope_id          UUID NOT NULL REFERENCES security_scopes (id),
    tool              TEXT NOT NULL,
    target            JSONB NOT NULL,
    target_label      TEXT NOT NULL,
    sandbox_run_id    UUID,
    job_id            UUID,
    purpose           TEXT NOT NULL,
    status            TEXT NOT NULL CHECK (status IN ('RUNNING','INGESTED','NOT_RUN')),
    summary           JSONB,
    requested_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    ingested_at       TIMESTAMPTZ
);
CREATE INDEX ix_security_scans_project ON security_scans (project_id, created_at DESC);
CREATE UNIQUE INDEX ux_security_scans_run ON security_scans (sandbox_run_id) WHERE sandbox_run_id IS NOT NULL;

-- Findings from tool output or AI review (FR-SCN-004, -005), following the defect lifecycle (FR-SCN-006).
CREATE TABLE security_findings (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    finding_key       TEXT NOT NULL,
    title             TEXT NOT NULL,
    description       TEXT NOT NULL DEFAULT '',
    cwe               INT,
    severity          TEXT NOT NULL CHECK (severity IN ('CRITICAL','HIGH','MEDIUM','LOW','INFORMATIONAL')),
    status            TEXT NOT NULL CHECK (status IN ('NEW','ASSIGNED','IN_PROGRESS','FIXED','RETEST','CLOSED','REOPENED',
                          'REJECTED','DEFERRED','ACCEPTED_RISK')),
    tool              TEXT NOT NULL,
    rule_id           TEXT NOT NULL DEFAULT '',
    location          JSONB NOT NULL DEFAULT '{}',
    fingerprint       TEXT NOT NULL,
    confirmation      TEXT NOT NULL CHECK (confirmation IN ('TOOL','AI_REVIEW','CONFIRMED')),
    review_category   TEXT,
    origin_scan_id    UUID REFERENCES security_scans (id),
    last_seen_scan_id UUID REFERENCES security_scans (id),
    evidence          JSONB NOT NULL DEFAULT '[]',
    assignee_id       UUID REFERENCES users (id),
    fix_commit        TEXT,
    fixed_at          TIMESTAMPTZ,
    created_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL,
    version           INT NOT NULL DEFAULT 1,
    CONSTRAINT ux_security_findings_key UNIQUE (project_id, finding_key),
    CONSTRAINT ux_security_findings_fingerprint UNIQUE (project_id, fingerprint),
    CONSTRAINT ck_security_findings_fixed CHECK (status NOT IN ('FIXED','RETEST') OR fix_commit IS NOT NULL),
    CONSTRAINT ck_security_findings_review CHECK ((confirmation <> 'TOOL' OR review_category IS NULL)
        AND (confirmation <> 'AI_REVIEW' OR review_category IS NOT NULL))
);
CREATE INDEX ix_security_findings_project ON security_findings (project_id, status);

-- Owner requests for deferral or risk acceptance of a finding (FR-DEF-005 applied to findings).
CREATE TABLE finding_owner_requests (
    id                UUID PRIMARY KEY,
    finding_id        UUID NOT NULL REFERENCES security_findings (id) ON DELETE CASCADE,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    target_status     TEXT NOT NULL CHECK (target_status IN ('DEFERRED','ACCEPTED_RISK')),
    justification     TEXT NOT NULL,
    requested_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    status            TEXT NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')),
    decided_by        UUID REFERENCES users (id),
    decision_comment  TEXT,
    created_at        TIMESTAMPTZ NOT NULL,
    decided_at        TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_finding_owner_requests_pending ON finding_owner_requests (finding_id) WHERE status = 'PENDING';

-- STRIDE threat models, versioned (SDD 11.3).
CREATE TABLE threat_models (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    version_no        INT NOT NULL,
    model             JSONB NOT NULL,
    change_note       TEXT NOT NULL DEFAULT '',
    created_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_threat_models_version UNIQUE (project_id, version_no)
);

-- The Security Tester agent gets the security tools.
INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id, max_steps,
        max_output_tokens, turn_timeout_seconds, notes, created_at)
SELECT gen_random_uuid(), v.role, v.version_no + 1,
       'You are the Security Tester of AI-SEP. Work only inside the confirmed security test scope: read it with read_security. If there is none, propose one with propose_security_scope (targets: the project''s sandbox test environments and its source; tools; time window; authorization statement) and stop: a person with Security Tester capability confirms it. Never target any other system. Build a STRIDE threat model per component with submit_threat_model. Run the scanners with run_scan (ZAP baseline or authenticated active scan against a test environment; Trivy filesystem, configuration, secret and image scans; Dependency-Check; SonarQube when configured); findings come only from their reports. Review code for authentication, authorization, IDOR, injection, SSRF and secrets problems and record each with submit_review_finding: it stays AI-REVIEW until you or a person confirm it with evidence (a scan finding, a sandbox run or a test execution). Move findings with update_finding; after a fix, re-run the originating check to verify it. Raise defects for confirmed findings with create_defect when a Developer must fix them.',
       '["read_requirements","read_baseline","read_architecture","read_plan","read_tests","read_defects","list_files","read_file","search_files","run_build","run_command","deploy_test_environment","read_security","propose_security_scope","submit_threat_model","run_scan","submit_review_finding","update_finding","create_defect","update_defect","generate_document_section","render_document"]'::jsonb,
       v.model_id, v.max_steps, v.max_output_tokens, v.turn_timeout_seconds, 'M14: security testing tools', now()
FROM agent_definitions d
JOIN agent_definition_versions v ON v.role = d.role AND v.version_no = d.active_version
WHERE d.role = 'SECURITY_TESTER';

UPDATE agent_definitions SET active_version = active_version + 1, updated_at = now() WHERE role = 'SECURITY_TESTER';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE DELETE ON threat_models FROM ${appRole}';
    END IF;
END
$$;
