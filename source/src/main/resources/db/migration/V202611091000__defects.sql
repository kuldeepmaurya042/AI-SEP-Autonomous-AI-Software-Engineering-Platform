-- M13 Defects (SDD 11.2, FR-DEF-001..007, FR-TST-009, BR-31).

CREATE TABLE defects (
    id                  UUID PRIMARY KEY,
    project_id          UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    defect_key          TEXT NOT NULL,
    title               TEXT NOT NULL,
    description         TEXT NOT NULL DEFAULT '',
    severity            TEXT NOT NULL CHECK (severity IN ('CRITICAL','HIGH','MEDIUM','LOW','INFORMATIONAL')),
    status              TEXT NOT NULL CHECK (status IN ('NEW','ASSIGNED','IN_PROGRESS','FIXED','RETEST','CLOSED','REOPENED',
                            'REJECTED','DEFERRED','ACCEPTED_RISK')),
    steps_to_reproduce  TEXT NOT NULL DEFAULT '',
    expected            TEXT NOT NULL DEFAULT '',
    actual              TEXT NOT NULL DEFAULT '',
    environment         TEXT NOT NULL DEFAULT '',
    source              TEXT NOT NULL CHECK (source IN ('TEST_EXECUTION','MANUAL','SECURITY_FINDING')),
    assignee_id         UUID REFERENCES users (id),
    fix_commit          TEXT,
    fixed_at            TIMESTAMPTZ,
    created_by          UUID NOT NULL REFERENCES users (id),
    agent_session_id    UUID,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    version             INT NOT NULL DEFAULT 1,
    CONSTRAINT ux_defects_key UNIQUE (project_id, defect_key),
    CONSTRAINT ck_defects_fixed CHECK (status NOT IN ('FIXED','RETEST') OR fix_commit IS NOT NULL)
);
CREATE INDEX ix_defects_project ON defects (project_id, status);

-- Links to test cases, executions, requirements, commits, findings, runs and releases (FR-DEF-003).
CREATE TABLE defect_links (
    id           UUID PRIMARY KEY,
    defect_id    UUID NOT NULL REFERENCES defects (id) ON DELETE CASCADE,
    link_type    TEXT NOT NULL CHECK (link_type IN ('REQUIREMENT','TEST_CASE','EXECUTION','COMMIT','FINDING','RUN','RELEASE')),
    target       TEXT NOT NULL,
    label        TEXT NOT NULL DEFAULT '',
    created_by   UUID REFERENCES users (id),
    created_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_defect_links UNIQUE (defect_id, link_type, target)
);

-- Every transition of a defect or (from M14) a security finding, with who or which job, when and why (FR-DEF-006).
CREATE TABLE issue_transitions (
    id                UUID PRIMARY KEY,
    issue_type        TEXT NOT NULL CHECK (issue_type IN ('DEFECT','FINDING')),
    issue_id          UUID NOT NULL,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    from_status       TEXT,
    to_status         TEXT NOT NULL,
    actor_id          UUID REFERENCES users (id),
    actor_kind        TEXT NOT NULL CHECK (actor_kind IN ('HUMAN','AGENT','SYSTEM')),
    agent_role        TEXT,
    job_id            UUID,
    agent_session_id  UUID,
    comment           TEXT NOT NULL DEFAULT '',
    evidence          JSONB NOT NULL DEFAULT '{}',
    at                TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_issue_transitions ON issue_transitions (issue_type, issue_id, at);

-- Deferral and risk acceptance proposed by a Tester wait for the Owner (FR-DEF-005).
CREATE TABLE defect_owner_requests (
    id                UUID PRIMARY KEY,
    defect_id         UUID NOT NULL REFERENCES defects (id) ON DELETE CASCADE,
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
CREATE UNIQUE INDEX ux_defect_owner_requests_pending ON defect_owner_requests (defect_id) WHERE status = 'PENDING';

-- Agents read defects; the Developer moves them up to FIXED and the Tester raises and verifies them.
INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id, max_steps,
        max_output_tokens, turn_timeout_seconds, notes, created_at)
SELECT gen_random_uuid(), v.role, v.version_no + 1,
       CASE v.role
         WHEN 'DEVELOPER' THEN v.system_prompt || ' Defects assigned to you are listed by read_defects. When you start one, move it to IN_PROGRESS with update_defect; when the fix is committed, move it to FIXED with the fix commit. You can never close, reject, defer or accept a defect: retest by a Tester decides.'
         ELSE v.system_prompt || ' When a test fails, raise a defect with create_defect from the failed execution (it is pre-filled with the case, execution and evidence). Close a defect in RETEST only with update_defect and a passing re-execution recorded after the fix; reopen it with a failing one. Deferral and risk acceptance need the Owner''s approval.'
       END,
       v.allowed_tools || '["read_defects"]'::jsonb,
       v.model_id, v.max_steps, v.max_output_tokens, v.turn_timeout_seconds, 'M13: defect tools', now()
FROM agent_definitions d
JOIN agent_definition_versions v ON v.role = d.role AND v.version_no = d.active_version
WHERE d.role IN ('DEVELOPER','TESTER','SECURITY_TESTER');

UPDATE agent_definitions SET active_version = active_version + 1, updated_at = now() WHERE role IN ('DEVELOPER','TESTER','SECURITY_TESTER');

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE, DELETE ON issue_transitions FROM ${appRole}';
    END IF;
END
$$;
