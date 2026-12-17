-- NFR-REL-04: test suites carry a version so a person's edit can be refused when the suite changed
-- since they opened it.
ALTER TABLE test_suites ADD COLUMN version INT NOT NULL DEFAULT 1 CHECK (version >= 1);
