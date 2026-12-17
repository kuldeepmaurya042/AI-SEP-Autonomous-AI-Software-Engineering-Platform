package com.aisep.ai.application;

import java.util.Set;

/**
 * Tool keys of the catalogue (SDD 6.4). Tools are implemented by their owning modules; definitions
 * may only list keys from this catalogue.
 */
final class AgentTools {

    private AgentTools() {}

    static final Set<String> CATALOGUE = Set.of(
            "read_requirements", "read_baseline",
            "submit_extracted_requirements", "submit_questionnaire", "submit_followups", "submit_registers",
            "submit_baseline_draft",
            "list_files", "read_file", "search_files", "write_file", "edit_file", "delete_file",
            "commit_changes", "open_pull_request",
            "run_build", "run_command", "deploy_test_environment",
            "submit_architecture", "submit_adr", "submit_diagram", "read_architecture",
            "propose_architecture_change", "resolve_architecture_change",
            "submit_implementation_plan",
            "write_test_asset", "submit_test_cases", "run_test_suite", "record_manual_procedure", "read_tests",
            "submit_heuristic_review",
            "create_defect", "update_defect", "read_defects",
            "submit_threat_model", "run_scan", "submit_review_finding", "read_security", "propose_security_scope",
            "update_finding",
            "read_documents", "generate_document_section", "render_document",
            "propose_plan", "delegate_task", "request_checkpoint", "read_plan");
}
