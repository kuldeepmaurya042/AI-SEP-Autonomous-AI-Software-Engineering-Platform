-- M9 Requirements and clarification (SRS FR-REQ-001..032, BR-22, BR-23; SDD 12.2).

-- Key counters per project and prefix: keys are never reused (FR-REQ-003).
CREATE TABLE requirement_key_counters (
    project_id  UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    prefix      TEXT NOT NULL,
    next_value  INT NOT NULL,
    PRIMARY KEY (project_id, prefix)
);

CREATE TABLE requirements (
    id                  UUID PRIMARY KEY,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    req_key             TEXT NOT NULL,
    type                TEXT NOT NULL CHECK (type IN ('FUNCTIONAL','NON_FUNCTIONAL','CONSTRAINT','INTERFACE','DATA')),
    status              TEXT NOT NULL CHECK (status IN ('PROPOSED','CONFIRMED','REJECTED','WITHDRAWN')),
    current_version     INT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_requirements_key UNIQUE (project_id, req_key)
);

-- Every edit is a new version (FR-REQ-002); versions are never changed.
CREATE TABLE requirement_versions (
    id                   UUID PRIMARY KEY,
    requirement_id       UUID NOT NULL REFERENCES requirements (id) ON DELETE CASCADE,
    version_no           INT NOT NULL CHECK (version_no >= 1),
    type                 TEXT NOT NULL,
    status               TEXT NOT NULL,
    text                 TEXT NOT NULL,
    priority             TEXT NOT NULL CHECK (priority IN ('MUST','SHOULD','COULD','WONT')),
    acceptance_criteria  TEXT NOT NULL DEFAULT '',
    source_refs          JSONB NOT NULL,
    rationale            TEXT NOT NULL DEFAULT '',
    change_note          TEXT NOT NULL DEFAULT '',
    created_by           UUID NOT NULL REFERENCES users (id),
    agent_session_id     UUID,
    created_at           TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_requirement_versions UNIQUE (requirement_id, version_no)
);

-- Clarification rounds: one consolidated questionnaire per round (FR-REQ-023).
CREATE TABLE clarification_rounds (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    round_no          INT NOT NULL,
    kind              TEXT NOT NULL CHECK (kind IN ('QUESTIONNAIRE','FOLLOW_UP')),
    coverage          JSONB NOT NULL,
    agent_session_id  UUID,
    created_by        UUID NOT NULL REFERENCES users (id),
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_clarification_rounds UNIQUE (project_id, round_no)
);
CREATE UNIQUE INDEX ux_clarification_rounds_session ON clarification_rounds (agent_session_id, kind)
    WHERE agent_session_id IS NOT NULL;

CREATE TABLE clarification_questions (
    id                  UUID PRIMARY KEY,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    round_id            UUID NOT NULL REFERENCES clarification_rounds (id) ON DELETE CASCADE,
    question_key        TEXT NOT NULL,
    related_req_keys    JSONB NOT NULL,
    category            TEXT NOT NULL,
    lens                TEXT,
    text                TEXT NOT NULL,
    reason              TEXT NOT NULL,
    impact              TEXT NOT NULL,
    priority            TEXT NOT NULL CHECK (priority IN ('MANDATORY','OPTIONAL')),
    suggested_answers   JSONB NOT NULL,
    parent_question_id  UUID REFERENCES clarification_questions (id),
    duplicate_of_id     UUID REFERENCES clarification_questions (id),
    status              TEXT NOT NULL CHECK (status IN ('OPEN','ANSWERED','ASSUMED','DUPLICATE')),
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_clarification_questions UNIQUE (project_id, question_key)
);

-- Answers, including partial saves (final = false) (FR-REQ-026). The latest row is the answer.
CREATE TABLE clarification_answers (
    id                UUID PRIMARY KEY,
    question_id       UUID NOT NULL REFERENCES clarification_questions (id) ON DELETE CASCADE,
    answer_text       TEXT NOT NULL,
    selected_options  JSONB NOT NULL,
    as_assumption     BOOLEAN NOT NULL,
    final             BOOLEAN NOT NULL,
    answered_by       UUID NOT NULL REFERENCES users (id),
    created_at        TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_clarification_answers_question ON clarification_answers (question_id, created_at DESC);

CREATE TABLE register_entries (
    id           UUID PRIMARY KEY,
    project_id   UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    register     TEXT NOT NULL CHECK (register IN ('ASSUMPTION','CONSTRAINT','RISK','OPEN_ISSUE')),
    entry_key    TEXT NOT NULL,
    text         TEXT NOT NULL,
    attributes   JSONB NOT NULL,
    source       TEXT NOT NULL CHECK (source IN ('ANALYST','ANSWER','USER')),
    question_id  UUID REFERENCES clarification_questions (id),
    created_by   UUID NOT NULL REFERENCES users (id),
    created_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_register_entries UNIQUE (project_id, entry_key)
);

-- Baselines are immutable once approved (FR-REQ-031).
CREATE TABLE requirement_baselines (
    id                  UUID PRIMARY KEY,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    baseline_no         INT NOT NULL,
    status              TEXT NOT NULL CHECK (status IN ('PENDING_APPROVAL','APPROVED','REJECTED','SUPERSEDED')),
    content_hash        TEXT NOT NULL,
    registers_snapshot  JSONB NOT NULL,
    summary             TEXT NOT NULL DEFAULT '',
    approval_id         UUID,
    change_request_id   UUID,
    created_by          UUID NOT NULL REFERENCES users (id),
    created_at          TIMESTAMPTZ NOT NULL,
    decided_at          TIMESTAMPTZ,
    CONSTRAINT ux_requirement_baselines UNIQUE (project_id, baseline_no)
);

CREATE TABLE baseline_items (
    baseline_id             UUID NOT NULL REFERENCES requirement_baselines (id) ON DELETE CASCADE,
    requirement_version_id  UUID NOT NULL REFERENCES requirement_versions (id),
    req_key                 TEXT NOT NULL,
    PRIMARY KEY (baseline_id, requirement_version_id)
);

-- Changes after baseline (FR-REQ-031, BR-23).
CREATE TABLE change_requests (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    cr_key            TEXT NOT NULL,
    title             TEXT NOT NULL,
    description       TEXT NOT NULL,
    changes           JSONB NOT NULL,
    status            TEXT NOT NULL CHECK (status IN ('PENDING_APPROVAL','APPROVED','REJECTED')),
    content_hash      TEXT NOT NULL,
    approval_id       UUID,
    baseline_from     INT NOT NULL,
    baseline_to       INT,
    created_by        UUID NOT NULL REFERENCES users (id),
    created_at        TIMESTAMPTZ NOT NULL,
    decided_at        TIMESTAMPTZ,
    CONSTRAINT ux_change_requests UNIQUE (project_id, cr_key)
);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON requirement_versions FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON baseline_items FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON clarification_answers FROM ${appRole}';
    END IF;
END
$$;
