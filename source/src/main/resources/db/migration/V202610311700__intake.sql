-- Document intake: logical documents, immutable versions with hash and scan/parse status, and the
-- fragments extracted in the parsing sandbox with their source references (SDD 10.1, 12.2; FR-DOC).
CREATE TABLE documents (
    id               UUID PRIMARY KEY,
    project_id       UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    logical_name     TEXT NOT NULL CHECK (length(logical_name) BETWEEN 1 AND 255),
    current_version  INT NOT NULL CHECK (current_version >= 1),
    created_by       UUID NOT NULL REFERENCES users (id),
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX ux_documents_name ON documents (project_id, lower(logical_name));

CREATE TABLE document_versions (
    id                 UUID PRIMARY KEY,
    document_id        UUID NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    version_no         INT NOT NULL CHECK (version_no >= 1),
    storage_path       TEXT NOT NULL,
    sha256             TEXT NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    size_bytes         BIGINT NOT NULL CHECK (size_bytes >= 0),
    original_filename  TEXT NOT NULL CHECK (length(original_filename) BETWEEN 1 AND 255),
    extension          TEXT NOT NULL CHECK (extension ~ '^[a-z]{2,4}$'),
    detected_type      TEXT NOT NULL,
    scan_status        TEXT NOT NULL CHECK (scan_status IN ('CLEAN','INFECTED','UNSCANNED','NOT_APPLICABLE')),
    scan_detail        TEXT,
    parse_status       TEXT NOT NULL CHECK (parse_status IN ('PENDING','RUNNING','OK','PARTIAL','EMPTY','ENCRYPTED',
                           'CORRUPT','FAILED','NOT_PARSED')),
    parse_detail       TEXT,
    job_id             UUID REFERENCES jobs (id),
    uploaded_by        UUID NOT NULL REFERENCES users (id),
    created_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_document_versions UNIQUE (document_id, version_no)
);

CREATE TABLE extracted_fragments (
    id                   UUID PRIMARY KEY,
    document_version_id  UUID NOT NULL REFERENCES document_versions (id) ON DELETE CASCADE,
    seq                  INT NOT NULL CHECK (seq >= 1),
    kind                 TEXT NOT NULL CHECK (kind IN ('TEXT','TABLE','OCR')),
    content              TEXT NOT NULL,
    source_ref           JSONB NOT NULL,
    ocr_confidence       NUMERIC(5,1),
    low_confidence       BOOLEAN NOT NULL DEFAULT FALSE,
    partial              BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT ux_extracted_fragments UNIQUE (document_version_id, seq)
);

-- Versions and fragments are evidence of what was submitted: never rewritten.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appRole}') THEN
        EXECUTE 'REVOKE UPDATE ON extracted_fragments FROM ${appRole}';
    END IF;
END
$$;
