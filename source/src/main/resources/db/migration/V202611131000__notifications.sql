-- M17 Notifications (SDD 11.4 notification module, FR-DSH-004, FR-DOC-005, FR-AIU-005).

-- In-app notifications. Written in the same transaction as the business change that caused them;
-- e-mail delivery is recorded per notification. Kept 180 days (aisep.notification.retention).
CREATE TABLE notifications (
    id            UUID PRIMARY KEY,
    user_id       UUID NOT NULL REFERENCES users(id),
    type          TEXT NOT NULL CHECK (type IN ('QUESTION_AWAITING_ANSWER','APPROVAL_PENDING','JOB_SUCCEEDED','JOB_FAILED',
                                                'JOB_PAUSED','PERMISSION_CHANGED','OPT_IN_CHANGED','SECURITY_ALERT',
                                                'BUDGET_THRESHOLD')),
    project_id    UUID REFERENCES projects(id) ON DELETE CASCADE,
    title         TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 200),
    body          TEXT NOT NULL CHECK (length(body) <= 2000),
    link          TEXT NOT NULL CHECK (link ~ '^/'),
    audit_seq     BIGINT NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL,
    read_at       TIMESTAMPTZ,
    email_status  TEXT NOT NULL DEFAULT 'NOT_REQUESTED'
                  CHECK (email_status IN ('NOT_REQUESTED','PENDING','SENT','FAILED')),
    email_at      TIMESTAMPTZ,
    UNIQUE (audit_seq, user_id, type)
);
CREATE INDEX ix_notifications_user ON notifications (user_id, created_at DESC);
CREATE INDEX ix_notifications_unread ON notifications (user_id) WHERE read_at IS NULL;
CREATE INDEX ix_notifications_created ON notifications (created_at);

-- E-mail preferences: off until the user turns it on; types empty means every type.
CREATE TABLE notification_preferences (
    user_id        UUID PRIMARY KEY REFERENCES users(id),
    email_enabled  BOOLEAN NOT NULL DEFAULT false,
    types          TEXT[] NOT NULL DEFAULT '{}',
    updated_at     TIMESTAMPTZ NOT NULL,
    version        BIGINT NOT NULL DEFAULT 0
);
