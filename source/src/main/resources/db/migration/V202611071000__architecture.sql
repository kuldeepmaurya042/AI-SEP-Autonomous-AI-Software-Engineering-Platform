-- M11 Architecture artifacts, diagrams, ADRs and architecture change requests (SRS FR-AGT-001..004, -011, BR-24).

-- One row per design artifact type of a project; every change is a new version (immutable).
CREATE TABLE architecture_artifacts (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    artifact_type    TEXT NOT NULL,
    current_version  INT NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_architecture_artifacts UNIQUE (project_id, artifact_type)
);

CREATE TABLE architecture_artifact_versions (
    id               UUID PRIMARY KEY,
    artifact_id      UUID NOT NULL REFERENCES architecture_artifacts (id) ON DELETE CASCADE,
    version_no       INT NOT NULL CHECK (version_no >= 1),
    title            TEXT NOT NULL,
    content          TEXT NOT NULL,
    basis            JSONB NOT NULL,
    inputs           JSONB NOT NULL,
    change_note      TEXT NOT NULL DEFAULT '',
    created_by       UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_architecture_artifact_versions UNIQUE (artifact_id, version_no)
);

-- Diagrams as PlantUML or Mermaid source; rendering to PNG/SVG belongs to document generation (M15).
CREATE TABLE architecture_diagrams (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    diagram_key      TEXT NOT NULL,
    version_no       INT NOT NULL CHECK (version_no >= 1),
    artifact_type    TEXT,
    title            TEXT NOT NULL,
    format           TEXT NOT NULL CHECK (format IN ('PLANTUML','MERMAID')),
    source           TEXT NOT NULL,
    created_by       UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_architecture_diagrams UNIQUE (project_id, diagram_key, version_no)
);

-- Architecture decision records (FR-AGT-003); a change is a new version of the same key.
CREATE TABLE architecture_decisions (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    adr_key          TEXT NOT NULL,
    version_no       INT NOT NULL CHECK (version_no >= 1),
    title            TEXT NOT NULL,
    status           TEXT NOT NULL CHECK (status IN ('PROPOSED','ACCEPTED','SUPERSEDED','DEPRECATED','REJECTED')),
    context          TEXT NOT NULL,
    decision         TEXT NOT NULL,
    alternatives     TEXT NOT NULL,
    consequences     TEXT NOT NULL,
    supersedes       TEXT,
    requirement_keys JSONB NOT NULL,
    created_by       UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_architecture_decisions UNIQUE (project_id, adr_key, version_no)
);

-- A Developer never changes the approved architecture; it asks for a change (FR-AGT-004, BR-24).
CREATE TABLE architecture_change_requests (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    acr_key          TEXT NOT NULL,
    title            TEXT NOT NULL,
    description      TEXT NOT NULL,
    affected         JSONB NOT NULL,
    status           TEXT NOT NULL CHECK (status IN ('OPEN','ACCEPTED','REJECTED')),
    resolution       TEXT,
    proposed_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id UUID,
    resolved_by      UUID REFERENCES users (id),
    created_at       TIMESTAMPTZ NOT NULL,
    resolved_at      TIMESTAMPTZ,
    CONSTRAINT ux_architecture_change_requests UNIQUE (project_id, acr_key)
);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON architecture_artifact_versions FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON architecture_diagrams FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON architecture_decisions FROM ${appRole}';
    END IF;
END
$$;
