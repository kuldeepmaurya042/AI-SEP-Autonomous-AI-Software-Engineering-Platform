-- NFR-OBS-03: the correlation ID of the originating request is kept on AI usage records and sandbox
-- runs, as it already is on jobs and audit records. Rows written before this migration have none.
ALTER TABLE ai_usage_records ADD COLUMN correlation_id TEXT;
ALTER TABLE sandbox_runs ADD COLUMN correlation_id TEXT;
CREATE INDEX ix_jobs_correlation ON jobs (correlation_id);
CREATE INDEX ix_sandbox_runs_correlation ON sandbox_runs (correlation_id);
CREATE INDEX ix_ai_usage_correlation ON ai_usage_records (correlation_id);
