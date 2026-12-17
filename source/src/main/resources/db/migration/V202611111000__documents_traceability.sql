-- M15 Documents and traceability (SDD 10.2, 12; FR-DGN-001..011, DATA-11, BR-33).

ALTER TABLE sandbox_runs DROP CONSTRAINT IF EXISTS sandbox_runs_kind_check;
ALTER TABLE sandbox_runs ADD CONSTRAINT sandbox_runs_kind_check CHECK (kind IN ('BUILD','TEST','SANDBOX','SCAN','RENDER'));
-- Render runs belong to document generation.
ALTER TABLE sandbox_runs DROP CONSTRAINT IF EXISTS sandbox_runs_purpose_check;
ALTER TABLE sandbox_runs ADD CONSTRAINT sandbox_runs_purpose_check
    CHECK (purpose IN ('MANUAL','DEVELOPER','TEST_STAGE','SECURITY_STAGE','DOCUMENTS'));

-- Release deliverables are approved one document at a time (FR-DGN-011, D-178): a deliverable
-- approval is not one of the six workflow checkpoints; one open request per document.
ALTER TABLE approval_policies DROP CONSTRAINT IF EXISTS approval_policies_checkpoint_check;
ALTER TABLE approval_policies ADD CONSTRAINT approval_policies_checkpoint_check CHECK (checkpoint IN ('REQUIREMENT_BASELINE',
    'ARCHITECTURE','DEVELOPMENT_PLAN','DEVELOPMENT_COMPLETION','TESTING_COMPLETION','FINAL_RELEASE','DOCUMENT_DELIVERABLE'));
INSERT INTO approval_policies (checkpoint, mandatory_all_modes, updated_at) VALUES ('DOCUMENT_DELIVERABLE', TRUE, now());
DROP INDEX ux_approvals_pending;
CREATE UNIQUE INDEX ux_approvals_pending ON approvals (project_id, checkpoint,
    (CASE WHEN checkpoint = 'DOCUMENT_DELIVERABLE' THEN artifact_id ELSE '' END)) WHERE decision = 'PENDING';

-- Templates per document type and format (FR-DGN-004, -005). document_type NULL is the default for every type.
CREATE TABLE document_templates (
    id             UUID PRIMARY KEY,
    document_type  TEXT,
    format         TEXT NOT NULL CHECK (format IN ('DOCX','MARKDOWN','HTML','TEXT')),
    version_no     INT NOT NULL,
    storage_path   TEXT NOT NULL,
    sha256         TEXT NOT NULL,
    size_bytes     BIGINT NOT NULL,
    status         TEXT NOT NULL CHECK (status IN ('ACTIVE','INACTIVE')),
    note           TEXT NOT NULL DEFAULT '',
    uploaded_by    UUID REFERENCES users (id),
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX ux_document_templates_version ON document_templates (COALESCE(document_type, '*'), format, version_no);
CREATE UNIQUE INDEX ux_document_templates_active ON document_templates (COALESCE(document_type, '*'), format)
    WHERE status = 'ACTIVE';

-- Generated documents (FR-DGN-001, -003, -006).
CREATE TABLE generated_documents (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    document_type    TEXT NOT NULL,
    doc_number       TEXT NOT NULL,
    title            TEXT NOT NULL,
    current_version  INT NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_generated_documents UNIQUE (project_id, document_type)
);

-- One version per generation: the model it was rendered from and the inputs it was built on (FR-DGN-007).
CREATE TABLE generated_document_versions (
    id                UUID PRIMARY KEY,
    document_id       UUID NOT NULL REFERENCES generated_documents (id) ON DELETE CASCADE,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    version_no        INT NOT NULL,
    status            TEXT NOT NULL CHECK (status IN ('RENDERING','INCOMPLETE','COMPLETE','REVIEW_REQUIRED',
                          'PENDING_APPROVAL','APPROVED','REJECTED','FAILED')),
    model             JSONB NOT NULL,
    inputs            JSONB NOT NULL,
    baseline_no       INT,
    commit_sha        TEXT,
    evidence_ids      JSONB NOT NULL DEFAULT '[]',
    adr_ids           JSONB NOT NULL DEFAULT '[]',
    missing_evidence  INT NOT NULL,
    review_reason     TEXT,
    approval_id       UUID,
    render_runs       JSONB NOT NULL DEFAULT '[]',
    render_detail     TEXT NOT NULL DEFAULT '',
    content_hash      TEXT NOT NULL,
    owner_role        TEXT NOT NULL,
    change_note       TEXT NOT NULL DEFAULT '',
    formats           JSONB NOT NULL DEFAULT '[]',
    job_id            UUID,
    generated_by      UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    completed_at      TIMESTAMPTZ,
    CONSTRAINT ux_generated_document_versions UNIQUE (document_id, version_no),
    -- A document with evidence gaps is never COMPLETE, submitted or approved (FR-DGN-009).
    CONSTRAINT ck_generated_complete CHECK (status NOT IN ('COMPLETE','PENDING_APPROVAL','APPROVED') OR missing_evidence = 0)
);
CREATE INDEX ix_generated_document_versions_project ON generated_document_versions (project_id, status);

CREATE TABLE generated_document_files (
    id             UUID PRIMARY KEY,
    version_id     UUID NOT NULL REFERENCES generated_document_versions (id) ON DELETE CASCADE,
    format         TEXT NOT NULL,
    file_name      TEXT NOT NULL,
    content_type   TEXT NOT NULL,
    storage_path   TEXT NOT NULL,
    sha256         TEXT NOT NULL,
    size_bytes     BIGINT NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_generated_document_files UNIQUE (version_id, file_name)
);

-- Narrative written for a section (by a person or the Documentation agent) from named source records (BR-33).
CREATE TABLE document_section_prose (
    id                UUID PRIMARY KEY,
    project_id        UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    document_type     TEXT NOT NULL,
    section_key       TEXT NOT NULL,
    text              TEXT NOT NULL,
    sources           JSONB NOT NULL,
    written_by        UUID NOT NULL REFERENCES users (id),
    agent_session_id  UUID,
    created_at        TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_document_section_prose ON document_section_prose (project_id, document_type, section_key, created_at DESC);

-- Trace links as first-class records (DATA-11): derived from the modules' own records, or added by people.
CREATE TABLE trace_links (
    id           UUID PRIMARY KEY,
    project_id   UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    from_type    TEXT NOT NULL,
    from_id      TEXT NOT NULL,
    to_type      TEXT NOT NULL,
    to_id        TEXT NOT NULL,
    link_type    TEXT NOT NULL,
    origin       TEXT NOT NULL CHECK (origin IN ('DERIVED','MANUAL')),
    label        TEXT NOT NULL DEFAULT '',
    created_by   UUID REFERENCES users (id),
    created_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_trace_links UNIQUE (project_id, from_type, from_id, to_type, to_id, link_type)
);
CREATE INDEX ix_trace_links_from ON trace_links (project_id, from_type, from_id);
CREATE INDEX ix_trace_links_to ON trace_links (project_id, to_type, to_id);

-- The Documentation agent gets the document tools.
INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id, max_steps,
        max_output_tokens, turn_timeout_seconds, notes, created_at)
SELECT gen_random_uuid(), v.role, v.version_no + 1,
       'You are the Documentation agent of AI-SEP. You produce the project''s documents from its records only. Read what exists with read_documents (types, their sections and the source records each section uses) and the read tools. Generate a document with render_document; tables, numbers, statuses and results are filled by the platform from records. Where a section needs narrative, write it with generate_document_section from the records the section lists, and name them as sources. Never invent implementation details, results or findings (BR-33): when the records do not support a statement, leave it out; the platform marks the section "Evidence not available" with the reason.',
       '["read_requirements","read_baseline","read_architecture","read_plan","read_tests","read_defects","read_security","list_files","read_file","search_files","read_documents","generate_document_section","render_document"]'::jsonb,
       v.model_id, v.max_steps, v.max_output_tokens, v.turn_timeout_seconds, 'M15: document tools', now()
FROM agent_definitions d
JOIN agent_definition_versions v ON v.role = d.role AND v.version_no = d.active_version
WHERE d.role = 'DOCUMENTATION';

UPDATE agent_definitions SET active_version = active_version + 1, updated_at = now() WHERE role = 'DOCUMENTATION';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE DELETE ON generated_document_versions FROM ${appRole}';
        EXECUTE 'REVOKE DELETE ON generated_document_files FROM ${appRole}';
        EXECUTE 'REVOKE UPDATE, DELETE ON document_section_prose FROM ${appRole}';
    END IF;
END
$$;
