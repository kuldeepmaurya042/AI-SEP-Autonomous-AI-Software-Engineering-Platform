-- M16 Release management (SDD 11.4, FR-RLS-001..005, REL-01..15).

-- Deployment verification runs (REL-13) execute the generated installation instructions.
ALTER TABLE sandbox_runs DROP CONSTRAINT IF EXISTS sandbox_runs_kind_check;
ALTER TABLE sandbox_runs ADD CONSTRAINT sandbox_runs_kind_check
    CHECK (kind IN ('BUILD','TEST','SANDBOX','SCAN','RENDER','DEPLOY'));
ALTER TABLE sandbox_runs DROP CONSTRAINT IF EXISTS sandbox_runs_purpose_check;
ALTER TABLE sandbox_runs ADD CONSTRAINT sandbox_runs_purpose_check
    CHECK (purpose IN ('MANUAL','DEVELOPER','TEST_STAGE','SECURITY_STAGE','DOCUMENTS','RELEASE'));

-- The latest evaluation of each release criterion, with its evidence links (FR-RLS-002).
CREATE TABLE release_criteria (
    project_id    UUID NOT NULL REFERENCES projects(id),
    criterion     TEXT NOT NULL CHECK (criterion ~ '^REL-[0-9]{2}$'),
    met           BOOLEAN NOT NULL,
    detail        TEXT NOT NULL,
    evidence      JSONB NOT NULL DEFAULT '[]',
    commit_sha    TEXT,
    evaluated_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (project_id, criterion)
);

-- Stage-complete statuses, each tracked on its own (FR-RLS-001; spec §20).
CREATE TABLE project_stage_status (
    project_id    UUID NOT NULL REFERENCES projects(id),
    status        TEXT NOT NULL CHECK (status IN ('DEVELOPMENT_COMPLETE','TESTING_COMPLETE','SECURITY_REVIEW_COMPLETE',
                      'DOCUMENTATION_COMPLETE')),
    met           BOOLEAN NOT NULL,
    reasons       JSONB NOT NULL DEFAULT '[]',
    met_since     TIMESTAMPTZ,
    evaluated_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (project_id, status)
);

-- Requirements released without full traceability, with the reason (REL-12).
CREATE TABLE release_deviations (
    id              UUID PRIMARY KEY,
    project_id      UUID NOT NULL REFERENCES projects(id),
    requirement_key TEXT NOT NULL,
    reason          TEXT NOT NULL CHECK (length(reason) BETWEEN 10 AND 2000),
    recorded_by     UUID NOT NULL REFERENCES users(id),
    created_at      TIMESTAMPTZ NOT NULL,
    withdrawn_by    UUID REFERENCES users(id),
    withdrawn_at    TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_release_deviation_active ON release_deviations (project_id, requirement_key) WHERE withdrawn_at IS NULL;

-- Deployment verification runs and the instructions they followed (REL-13).
CREATE TABLE deployment_verifications (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects(id),
    run_id           UUID NOT NULL REFERENCES sandbox_runs(id),
    commit_sha       TEXT NOT NULL,
    guide_version_id UUID NOT NULL REFERENCES generated_document_versions(id),
    environment      TEXT,
    commands         JSONB NOT NULL,
    requested_by     UUID NOT NULL REFERENCES users(id),
    created_at       TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_deployment_verifications_project ON deployment_verifications (project_id, created_at DESC);

-- Release candidates and releases (FR-RLS-004, -005). A candidate is prepared when REL-01..13 and
-- REL-15 are met at a commit; it becomes RELEASED with the final release approval, or SUPERSEDED.
CREATE TABLE releases (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects(id),
    release_no       INT NOT NULL,
    release_key      TEXT NOT NULL,
    version_label    TEXT NOT NULL,
    commit_sha       TEXT NOT NULL,
    status           TEXT NOT NULL CHECK (status IN ('PREPARING','CANDIDATE','RELEASED','SUPERSEDED','FAILED')),
    manifest         JSONB,
    manifest_sha256  TEXT,
    package_path     TEXT,
    package_sha256   TEXT,
    package_size     BIGINT,
    detail           TEXT NOT NULL DEFAULT '',
    approval_id      UUID REFERENCES approvals(id),
    job_id           UUID,
    created_by       UUID REFERENCES users(id),
    created_at       TIMESTAMPTZ NOT NULL,
    released_at      TIMESTAMPTZ,
    superseded_at    TIMESTAMPTZ,
    UNIQUE (project_id, release_no),
    UNIQUE (project_id, release_key),
    CONSTRAINT ck_release_recorded CHECK (status NOT IN ('CANDIDATE','RELEASED')
        OR (manifest IS NOT NULL AND manifest_sha256 IS NOT NULL AND package_path IS NOT NULL AND package_sha256 IS NOT NULL)),
    CONSTRAINT ck_release_released CHECK (status <> 'RELEASED' OR (approval_id IS NOT NULL AND released_at IS NOT NULL))
);
-- At most one release in preparation or awaiting approval per project.
CREATE UNIQUE INDEX ux_releases_open ON releases (project_id) WHERE status IN ('PREPARING','CANDIDATE');

CREATE TABLE release_artifacts (
    id            UUID PRIMARY KEY,
    release_id    UUID NOT NULL REFERENCES releases(id),
    kind          TEXT NOT NULL CHECK (kind IN ('SOURCE','BUILD','DOCUMENT','REPORT','MANIFEST')),
    name          TEXT NOT NULL,
    storage_path  TEXT NOT NULL,
    sha256        TEXT NOT NULL,
    size_bytes    BIGINT NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL,
    UNIQUE (release_id, name)
);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE DELETE ON releases FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON release_artifacts FROM ${appRole}';
        EXECUTE 'REVOKE DELETE ON release_deviations FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON deployment_verifications FROM ${appRole}';
    END IF;
END
$$;
