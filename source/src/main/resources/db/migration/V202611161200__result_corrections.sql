-- DATA-10: a person's test result is corrected by a new result that names the one it corrects; the
-- earlier record is never changed. Each result is corrected at most once.
ALTER TABLE test_executions ADD COLUMN corrects UUID REFERENCES test_executions (id);
CREATE UNIQUE INDEX ux_test_executions_corrects ON test_executions (corrects) WHERE corrects IS NOT NULL;
