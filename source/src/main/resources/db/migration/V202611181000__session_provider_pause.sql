-- NFR-REL-02: an agent session pauses, instead of failing, when the AI provider stays unavailable
-- after the gateway's retries.
ALTER TABLE agent_sessions DROP CONSTRAINT agent_sessions_status_check;
ALTER TABLE agent_sessions ADD CONSTRAINT agent_sessions_status_check CHECK (status IN ('QUEUED','RUNNING','COMPLETED',
    'FAILED','CANCELLED','CANCELLED_PERMISSION','PAUSED_BUDGET','BLOCKED_OPT_IN','PAUSED_PROVIDER','STEP_LIMIT'));
