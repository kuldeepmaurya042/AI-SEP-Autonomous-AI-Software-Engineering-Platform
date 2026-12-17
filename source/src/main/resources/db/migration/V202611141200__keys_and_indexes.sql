-- Phase 6, DATA-03: primary keys on the three association tables that had only UNIQUE constraints, and
-- an index for every foreign key except those to users (users are never deleted: users_no_delete) so
-- cascading deletes and joins from the parent do not scan the child table. SchemaRulesIT enforces both.
-- The UNIQUE constraints become primary keys on the same columns (no foreign key references them).
ALTER TABLE user_capabilities DROP CONSTRAINT ux_user_capabilities,
    ADD CONSTRAINT pk_user_capabilities PRIMARY KEY (user_id, capability_id);
ALTER TABLE project_members DROP CONSTRAINT ux_project_members,
    ADD CONSTRAINT pk_project_members PRIMARY KEY (project_id, user_id);
ALTER TABLE project_optins DROP CONSTRAINT project_optins_id_key,
    ADD CONSTRAINT pk_project_optins PRIMARY KEY (id);

CREATE INDEX ix_agent_definition_versions_model_id ON agent_definition_versions (model_id);
CREATE INDEX ix_agent_tool_calls_child_job_id ON agent_tool_calls (child_job_id);
CREATE INDEX ix_agent_tool_calls_message_id ON agent_tool_calls (message_id);
CREATE INDEX ix_ai_usage_records_price_id ON ai_usage_records (price_id);
CREATE INDEX ix_approvals_checkpoint ON approvals (checkpoint);
CREATE INDEX ix_baseline_items_requirement_version_id ON baseline_items (requirement_version_id);
CREATE INDEX ix_clarification_questions_duplicate_of_id ON clarification_questions (duplicate_of_id);
CREATE INDEX ix_clarification_questions_parent_question_id ON clarification_questions (parent_question_id);
CREATE INDEX ix_clarification_questions_round_id ON clarification_questions (round_id);
CREATE INDEX ix_defect_owner_requests_project_id ON defect_owner_requests (project_id);
CREATE INDEX ix_deployment_verifications_guide_version_id ON deployment_verifications (guide_version_id);
CREATE INDEX ix_deployment_verifications_run_id ON deployment_verifications (run_id);
CREATE INDEX ix_document_versions_job_id ON document_versions (job_id);
CREATE INDEX ix_finding_owner_requests_project_id ON finding_owner_requests (project_id);
CREATE INDEX ix_issue_transitions_project_id ON issue_transitions (project_id);
CREATE INDEX ix_notifications_project_id ON notifications (project_id);
CREATE INDEX ix_preflight_reports_plan_id ON preflight_reports (plan_id);
CREATE INDEX ix_preflight_reports_project_id ON preflight_reports (project_id);
CREATE INDEX ix_project_optins_disclosure_version ON project_optins (disclosure_version);
CREATE INDEX ix_project_tasks_plan_id ON project_tasks (plan_id);
CREATE INDEX ix_register_entries_question_id ON register_entries (question_id);
CREATE INDEX ix_releases_approval_id ON releases (approval_id);
CREATE INDEX ix_sandbox_runs_image_id ON sandbox_runs (image_id);
CREATE INDEX ix_sandbox_runs_job_id ON sandbox_runs (job_id);
CREATE INDEX ix_security_findings_last_seen_scan_id ON security_findings (last_seen_scan_id);
CREATE INDEX ix_security_findings_origin_scan_id ON security_findings (origin_scan_id);
CREATE INDEX ix_security_scans_scope_id ON security_scans (scope_id);
CREATE INDEX ix_task_dependencies_depends_on_task_id ON task_dependencies (depends_on_task_id);
CREATE INDEX ix_test_cases_plan_id ON test_cases (plan_id);
CREATE INDEX ix_test_executions_case_version_id ON test_executions (case_version_id);
CREATE INDEX ix_test_executions_project_id ON test_executions (project_id);
CREATE INDEX ix_test_executions_sandbox_run_id ON test_executions (sandbox_run_id);
CREATE INDEX ix_test_executions_test_run_id ON test_executions (test_run_id);
CREATE INDEX ix_test_runs_project_id ON test_runs (project_id);
CREATE INDEX ix_test_runs_suite_id ON test_runs (suite_id);
