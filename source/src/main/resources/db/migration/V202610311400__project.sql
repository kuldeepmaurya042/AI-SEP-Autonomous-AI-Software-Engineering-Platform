-- Projects, membership, settings and ownership transfers (SDD 12.2; FR-PRJ, BR-10..14).
CREATE TABLE projects (
    id               UUID PRIMARY KEY,
    key              TEXT NOT NULL CHECK (key ~ '^[A-Z][A-Z0-9]{1,9}$'),
    name             TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 120),
    description      TEXT NOT NULL DEFAULT '' CHECK (length(description) <= 4000),
    owner_id         UUID NOT NULL REFERENCES users (id),
    state            TEXT NOT NULL CHECK (state IN ('DRAFT','ANALYSIS','CLARIFICATION','BASELINE_PENDING','BASELINED',
                         'IN_PROGRESS','AWAITING_APPROVAL','PAUSED_BLOCKED','PAUSED_BUDGET','FROZEN',
                         'READY_FOR_RELEASE','RELEASED','DELIVERED_LIMITED_SCOPE','ARCHIVED')),
    previous_state   TEXT CHECK (previous_state IS NULL OR previous_state NOT IN ('FROZEN','ARCHIVED')),
    autonomy_mode    TEXT NOT NULL CHECK (autonomy_mode IN ('AUTONOMOUS','APPROVAL_BASED')),
    repository_mode  TEXT NOT NULL CHECK (repository_mode IN ('GITHUB','GITLAB','LOCAL')),
    created_by       UUID NOT NULL REFERENCES users (id),
    archived_at      TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    version          BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_projects_suspended CHECK ((state IN ('FROZEN','ARCHIVED')) = (previous_state IS NOT NULL))
);
CREATE UNIQUE INDEX ux_projects_key ON projects (key);
CREATE INDEX ix_projects_owner ON projects (owner_id);
CREATE INDEX ix_projects_state ON projects (state);

CREATE TABLE project_members (
    project_id  UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    user_id     UUID NOT NULL REFERENCES users (id),
    role        TEXT NOT NULL CHECK (role IN ('OWNER','CONTRIBUTOR','VIEWER')),
    added_by    UUID NOT NULL REFERENCES users (id),
    added_at    TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_project_members UNIQUE (project_id, user_id)
);
-- Exactly one Owner per project (BR-10): at most one by this index, at least one by the service
-- (the owner row is written with the project and only ever swapped inside one transaction).
CREATE UNIQUE INDEX ux_project_members_one_owner ON project_members (project_id) WHERE role = 'OWNER';
CREATE INDEX ix_project_members_user ON project_members (user_id);

CREATE TABLE project_settings (
    project_id      UUID PRIMARY KEY REFERENCES projects (id) ON DELETE CASCADE,
    target_scope    TEXT[] NOT NULL,
    build_commands  JSONB NOT NULL DEFAULT '[]'::jsonb,
    test_commands   JSONB NOT NULL DEFAULT '[]'::jsonb,
    cycle_limit     INT NOT NULL DEFAULT 5 CHECK (cycle_limit BETWEEN 1 AND 20),
    updated_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_project_settings_scope CHECK (target_scope <@ ARRAY['ARCHITECTURE','DEVELOPMENT','TESTING',
        'SECURITY_REVIEW','DOCUMENTATION']::TEXT[])
);

CREATE TABLE ownership_transfers (
    id                   UUID PRIMARY KEY,
    project_id           UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    from_user            UUID NOT NULL REFERENCES users (id),
    to_user              UUID NOT NULL REFERENCES users (id),
    status               TEXT NOT NULL CHECK (status IN ('PENDING','ACCEPTED','DECLINED','CANCELLED','REASSIGNED')),
    admin_justification  TEXT,
    created_at           TIMESTAMPTZ NOT NULL,
    decided_at           TIMESTAMPTZ,
    CONSTRAINT ck_ownership_transfers_admin CHECK ((status = 'REASSIGNED') = (admin_justification IS NOT NULL))
);
CREATE UNIQUE INDEX ux_ownership_transfers_pending ON ownership_transfers (project_id) WHERE status = 'PENDING';
CREATE INDEX ix_ownership_transfers_to ON ownership_transfers (to_user, status);
