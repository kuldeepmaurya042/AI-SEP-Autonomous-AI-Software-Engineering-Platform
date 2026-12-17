-- Spring Modulith event publication registry (transactional outbox), schema v2 for PostgreSQL.
-- Managed by Flyway instead of Modulith's own initializer (SDD 4, DATA-02).
CREATE TABLE event_publication (
    id                      UUID NOT NULL,
    listener_id             TEXT NOT NULL,
    event_type              TEXT NOT NULL,
    serialized_event        TEXT NOT NULL,
    publication_date        TIMESTAMPTZ NOT NULL,
    completion_date         TIMESTAMPTZ,
    status                  TEXT,
    completion_attempts     INT,
    last_resubmission_date  TIMESTAMPTZ,
    PRIMARY KEY (id)
);
CREATE INDEX event_publication_serialized_event_hash_idx ON event_publication USING hash (serialized_event);
CREATE INDEX event_publication_by_completion_date_idx ON event_publication (completion_date);
