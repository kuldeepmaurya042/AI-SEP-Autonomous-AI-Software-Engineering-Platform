-- Approvals: checkpoint policies, decisions bound to an artifact hash, destructive-operation
-- authorizations (SDD 12.2, 5.4, 7.2; FR-APR-001..009, BR-11, BR-12, BR-20).
CREATE TABLE approval_policies (
    checkpoint           TEXT PRIMARY KEY CHECK (checkpoint IN ('REQUIREMENT_BASELINE','ARCHITECTURE',
                             'DEVELOPMENT_PLAN','DEVELOPMENT_COMPLETION','TESTING_COMPLETION','FINAL_RELEASE')),
    mandatory_all_modes  BOOLEAN NOT NULL,
    updated_by           UUID REFERENCES users (id),
    updated_at           TIMESTAMPTZ NOT NULL,
    -- The baseline approval is required in both modes and cannot be switched off (FR-APR-002).
    CONSTRAINT ck_approval_policies_baseline CHECK (checkpoint <> 'REQUIREMENT_BASELINE' OR mandatory_all_modes)
);
INSERT INTO approval_policies (checkpoint, mandatory_all_modes, updated_at) VALUES
    ('REQUIREMENT_BASELINE', TRUE, now()),
    ('ARCHITECTURE', FALSE, now()),
    ('DEVELOPMENT_PLAN', FALSE, now()),
    ('DEVELOPMENT_COMPLETION', FALSE, now()),
    ('TESTING_COMPLETION', FALSE, now()),
    ('FINAL_RELEASE', FALSE, now());

CREATE TABLE approvals (
    id             UUID PRIMARY KEY,
    project_id     UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    checkpoint     TEXT NOT NULL REFERENCES approval_policies (checkpoint),
    artifact_type  TEXT NOT NULL CHECK (artifact_type ~ '^[a-z][a-z0-9_-]{1,40}$'),
    artifact_id    TEXT NOT NULL CHECK (length(artifact_id) BETWEEN 1 AND 200),
    artifact_hash  TEXT NOT NULL CHECK (artifact_hash ~ '^[0-9a-f]{64}$'),
    summary        TEXT NOT NULL DEFAULT '' CHECK (length(summary) <= 2000),
    requested_by   UUID REFERENCES users (id),
    requested_at   TIMESTAMPTZ NOT NULL,
    decision       TEXT NOT NULL CHECK (decision IN ('PENDING','APPROVED','REJECTED','CHANGES_REQUESTED','SUPERSEDED')),
    decided_by     UUID REFERENCES users (id),
    decider_role   TEXT CHECK (decider_role IN ('OWNER','ADMIN')),
    decision_type  TEXT CHECK (decision_type IN ('OWNER','ADMIN_OVERRIDE')),
    comment        TEXT CHECK (comment IS NULL OR length(comment) <= 4000),
    decided_at     TIMESTAMPTZ,
    CONSTRAINT ck_approvals_decided CHECK (
        (decision IN ('PENDING','SUPERSEDED')) OR (decided_by IS NOT NULL AND decision_type IS NOT NULL AND decided_at IS NOT NULL)),
    CONSTRAINT ck_approvals_comment CHECK (
        decision NOT IN ('REJECTED','CHANGES_REQUESTED') AND decision_type IS DISTINCT FROM 'ADMIN_OVERRIDE'
        OR (comment IS NOT NULL AND length(btrim(comment)) > 0))
);
-- One open request per project and checkpoint.
CREATE UNIQUE INDEX ux_approvals_pending ON approvals (project_id, checkpoint) WHERE decision = 'PENDING';
CREATE INDEX ix_approvals_project ON approvals (project_id, checkpoint, requested_at DESC);

CREATE TABLE destructive_authorizations (
    id            UUID PRIMARY KEY,
    project_id    UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    operation     TEXT NOT NULL CHECK (operation ~ '^[A-Z][A-Z_]{2,60}$'),
    target        TEXT NOT NULL CHECK (length(target) BETWEEN 1 AND 500),
    reason        TEXT NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 2000),
    requested_by  UUID NOT NULL REFERENCES users (id),
    requested_at  TIMESTAMPTZ NOT NULL,
    status        TEXT NOT NULL CHECK (status IN ('REQUESTED','APPROVED','REJECTED','USED','EXPIRED')),
    approved_by   UUID REFERENCES users (id),
    approved_at   TIMESTAMPTZ,
    expires_at    TIMESTAMPTZ,
    used_at       TIMESTAMPTZ,
    CONSTRAINT ck_destructive_approved CHECK (status IN ('REQUESTED','REJECTED')
        OR (approved_by IS NOT NULL AND approved_at IS NOT NULL AND expires_at IS NOT NULL)),
    CONSTRAINT ck_destructive_used CHECK ((status = 'USED') = (used_at IS NOT NULL))
);
CREATE INDEX ix_destructive_lookup ON destructive_authorizations (project_id, requested_by, operation, status);

-- Governance: versioned opt-in disclosures and per-project opt-in scopes (FR-AIG-001..006, BR-50).
CREATE TABLE optin_disclosures (
    version        INT PRIMARY KEY CHECK (version >= 1),
    text           TEXT NOT NULL CHECK (length(btrim(text)) BETWEEN 1 AND 20000),
    provider_mode  TEXT NOT NULL CHECK (length(provider_mode) BETWEEN 1 AND 200),
    published_by   UUID REFERENCES users (id),
    published_at   TIMESTAMPTZ NOT NULL
);

CREATE TABLE project_optins (
    id                  UUID NOT NULL UNIQUE,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    scope               TEXT NOT NULL CHECK (scope IN ('REQ_DOCS','SOURCE_CODE')),
    status              TEXT NOT NULL CHECK (status IN ('REQUESTED','APPROVED','REJECTED','REVOKED')),
    disclosure_version  INT NOT NULL REFERENCES optin_disclosures (version),
    requested_by        UUID NOT NULL REFERENCES users (id),
    requested_at        TIMESTAMPTZ NOT NULL,
    decided_by          UUID REFERENCES users (id),
    decided_at          TIMESTAMPTZ,
    comment             TEXT CHECK (comment IS NULL OR length(comment) <= 2000),
    version             BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ux_project_optins UNIQUE (project_id, scope),
    CONSTRAINT ck_project_optins_decided CHECK (status = 'REQUESTED' OR (decided_by IS NOT NULL AND decided_at IS NOT NULL))
);
CREATE INDEX ix_project_optins_status ON project_optins (status);

-- Decision and disclosure history is evidence: never rewritten by the application.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE, TRUNCATE ON optin_disclosures FROM ${appRole}';
        EXECUTE 'REVOKE DELETE, TRUNCATE ON approval_policies FROM ${appRole}';
    END IF;
END
$$;

-- Initial disclosure. The retention paragraph restates Anthropic's published policy for API customers
-- as checked on 2026-10-31; administrators publish a new version if their agreement differs.
INSERT INTO optin_disclosures (version, provider_mode, published_at, text) VALUES (1, 'Anthropic API (commercial terms)', now(),
$disclosure$Cloud AI processing: disclosure, version 1

What is sent. When an administrator approves a scope for this project, AI-SEP may send project content of that scope to the AI provider as part of agent requests. "Requirements & documents" covers uploaded documents and their extracted text, requirements, clarification questions and answers, and generated design documents. "Source code" covers repository files, build and test output and scan results. Only the content an agent step needs is sent, and values that look like credentials are masked first.

To whom. Anthropic PBC, through the Anthropic API (Claude models), using the API key your administrator configured.

How long the provider keeps it. Anthropic's published policy for API customers (privacy.claude.com, article 7996866, checked on 31 October 2026) states that inputs and outputs are deleted from Anthropic's systems within 30 days of receipt or generation, except when a feature with longer retention under your control is used, when a different agreement such as zero data retention applies, when content is kept longer to enforce the Usage Policy (flagged content up to 2 years), or when the law requires it. Your organization's agreement with Anthropic may differ; the administrator must publish a new version of this disclosure if it does.

Risks. The content leaves your infrastructure and is processed by a third party. A provider-side incident could expose it. AI output can be wrong; it is reviewed at the approval checkpoints and is never treated as test evidence by itself. Text inside uploaded files or repositories may try to steer the AI; AI-SEP treats such text as data and checks every action the AI requests against your permissions.

Revocation. An administrator can revoke a scope at any time; it takes effect at the next agent step. Content already sent remains subject to the provider's retention described above.$disclosure$);
