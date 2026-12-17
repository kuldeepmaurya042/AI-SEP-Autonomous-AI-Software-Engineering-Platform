package com.aisep.access.api;

import static com.aisep.access.api.AdminAccess.ACT;
import static com.aisep.access.api.AdminAccess.READ;
import static com.aisep.access.api.Capability.ARCHITECT;
import static com.aisep.access.api.Capability.DEVELOPER;
import static com.aisep.access.api.Capability.DOCUMENTATION;
import static com.aisep.access.api.Capability.SECURITY_TESTER;
import static com.aisep.access.api.Capability.TESTER;
import static com.aisep.access.api.ContentScope.REQ_DOCS;
import static com.aisep.access.api.ContentScope.SOURCE_CODE;
import static com.aisep.access.api.OperationSpec.admin;
import static com.aisep.access.api.OperationSpec.adminProject;
import static com.aisep.access.api.OperationSpec.project;
import static com.aisep.access.api.OperationSpec.publicAccess;
import static com.aisep.access.api.OperationSpec.self;
import static com.aisep.access.api.OperationSpec.user;
import static com.aisep.access.api.ProjectRole.CONTRIBUTOR;
import static com.aisep.access.api.ProjectRole.OWNER;
import static com.aisep.access.api.ProjectRole.VIEWER;

/**
 * Every action that can be authorized (SDD 5.3, ADR-06). Web endpoints declare one with
 * {@code @RequiresAccess}, job handlers and agent tools name one, and {@code AccessDecisionService}
 * evaluates it. A new feature adds a constant here; the build fails if an endpoint has none (SEC-01).
 *
 * <p>Allowed project workflow states (SRS section 6) are evaluated by the project module's
 * {@code ProjectAccessPolicy} from the operation, so they live next to the state machine (M3).
 */
public enum Operation {

    // Public and self-service ------------------------------------------------------------------
    SYSTEM_INFO_READ(publicAccess()),
    SETUP(publicAccess()),
    AUTH_PUBLIC(publicAccess()),
    AUTH_SELF(self()),
    OWN_ACCESS_READ(self()),

    // Administration (application level) -------------------------------------------------------
    USER_READ(admin()),
    API_DOCS_READ(admin()),
    USER_CREATE(admin()),
    USER_UPDATE(admin()),
    USER_ACTIVATE(admin()),
    USER_DEACTIVATE(admin()),
    USER_LOCK(admin()),
    USER_UNLOCK(admin()),
    USER_PASSWORD_RESET(admin()),
    USER_MFA_RESET(admin()),
    USER_ACTIVITY_READ(admin()),
    CAPABILITY_READ(admin()),
    CAPABILITY_GRANT(admin()),
    CAPABILITY_REVOKE(admin()),
    SECURITY_SETTINGS(admin()),
    AI_CONFIG(admin()),
    PLATFORM_CONFIG(admin()),
    OPTIN_DECIDE(admin()),
    AUDIT_READ(admin()),
    USAGE_READ(admin()),

    // Application level for every user ---------------------------------------------------------
    USER_DIRECTORY_READ(user()),
    PROJECT_LIST(user()),
    PROJECT_CREATE(user()),
    OWNERSHIP_TRANSFER_DECIDE(user()),
    DASHBOARD_READ(user()),
    NOTIFICATION_READ(user()),
    NOTIFICATION_UPDATE(user()),
    DASHBOARD_ADMIN_READ(admin()),
    EVENTS_STREAM(user()),

    // Projects and membership ------------------------------------------------------------------
    PROJECT_READ(project(VIEWER).adminMay(READ)),
    PROJECT_UPDATE(project(OWNER)),
    PROJECT_SETTINGS_UPDATE(project(OWNER)),
    PROJECT_ARCHIVE(project(OWNER).adminMay(ACT)),
    PROJECT_RESTORE(adminProject()),
    PROJECT_HARD_DELETE(adminProject().destructiveOperation()),
    OWNERSHIP_REASSIGN(adminProject()),
    MEMBER_READ(project(VIEWER).adminMay(READ)),
    MEMBER_MANAGE(project(OWNER).adminMay(ACT)),
    OWNERSHIP_TRANSFER_PROPOSE(project(OWNER)),
    PROJECT_EVENTS_STREAM(project(VIEWER).adminMay(READ)),

    // Governance and approvals -----------------------------------------------------------------
    OPTIN_READ(project(VIEWER).adminMay(READ)),
    OPTIN_REQUEST(project(OWNER)),
    APPROVAL_READ(project(VIEWER).adminMay(READ)),
    CHECKPOINT_DECIDE(project(OWNER).adminMay(ACT)),
    DESTRUCTIVE_REQUEST(project(CONTRIBUTOR).adminMay(ACT)),
    DESTRUCTIVE_APPROVE(project(OWNER).adminMay(ACT)),

    // Document intake and requirements (Requirements Analyst is built in) ----------------------
    DOCUMENT_UPLOAD(project(CONTRIBUTOR)),
    DOCUMENT_READ(project(VIEWER).adminMay(READ)),
    REQUIREMENT_READ(project(VIEWER).adminMay(READ)),
    REQUIREMENT_EDIT(project(CONTRIBUTOR)),
    CLARIFICATION_ANSWER(project(CONTRIBUTOR)),
    ANALYST_RUN(project(CONTRIBUTOR).cloud(REQ_DOCS)),
    BASELINE_EXPORT(project(VIEWER).adminMay(READ)),
    CHANGE_REQUEST_CREATE(project(CONTRIBUTOR)),

    // Orchestration and jobs (Orchestrator is built in) ----------------------------------------
    PLAN_READ(project(VIEWER).adminMay(READ)),
    PLAN_CREATE(project(CONTRIBUTOR).cloud(REQ_DOCS)),
    EXECUTION_CONTROL(project(CONTRIBUTOR)),
    AGENT_SESSION_READ(project(VIEWER).adminMay(READ)),
    JOB_READ(project(VIEWER).adminMay(READ)),
    JOB_CONTROL(project(CONTRIBUTOR)),

    // Architect --------------------------------------------------------------------------------
    ARCHITECTURE_RUN(project(CONTRIBUTOR).capability(ARCHITECT).cloud(REQ_DOCS)),

    // Source control and development -----------------------------------------------------------
    REPO_CONFIGURE(project(OWNER)),
    SOURCE_READ(project(VIEWER).adminMay(READ)),
    DEVELOPER_RUN(project(CONTRIBUTOR).capability(DEVELOPER).cloud(SOURCE_CODE)),
    DEV_PLAN_SUBMIT(project(CONTRIBUTOR).capability(DEVELOPER)),
    CODE_WRITE(project(CONTRIBUTOR).capability(DEVELOPER).cloud(SOURCE_CODE)),
    REPO_IMPORT(project(CONTRIBUTOR).capability(DEVELOPER)),
    GIT_COMMIT(project(CONTRIBUTOR).capability(DEVELOPER)),
    GIT_PUSH_FEATURE(project(CONTRIBUTOR).capability(DEVELOPER)),
    GIT_PUSH_PROTECTED(project(CONTRIBUTOR).capability(DEVELOPER).destructiveOperation()),
    GIT_FORCE_PUSH(project(CONTRIBUTOR).capability(DEVELOPER).destructiveOperation()),
    GIT_BRANCH_DELETE(project(CONTRIBUTOR).capability(DEVELOPER).destructiveOperation()),
    DEFECT_FIX(project(CONTRIBUTOR).capability(DEVELOPER)),

    // Execution environment --------------------------------------------------------------------
    BUILD_RUN(project(CONTRIBUTOR).capability(DEVELOPER, TESTER, SECURITY_TESTER)),
    SANDBOX_RUN(project(CONTRIBUTOR).capability(DEVELOPER, TESTER, SECURITY_TESTER)),
    TEST_ENV_DEPLOY(project(CONTRIBUTOR).capability(TESTER, SECURITY_TESTER)),
    RUN_LOG_READ(project(VIEWER).adminMay(READ)),

    // Testing ----------------------------------------------------------------------------------
    TEST_READ(project(VIEWER).adminMay(READ)),
    TESTER_RUN(project(CONTRIBUTOR).capability(TESTER).cloud(SOURCE_CODE)),
    TEST_DESIGN(project(CONTRIBUTOR).capability(TESTER)),
    TEST_EXECUTE(project(CONTRIBUTOR).capability(TESTER)),
    TEST_MANUAL_RECORD(project(CONTRIBUTOR).capability(TESTER)),

    // Defects ----------------------------------------------------------------------------------
    DEFECT_READ(project(VIEWER).adminMay(READ)),
    DEFECT_RAISE(project(CONTRIBUTOR).capability(TESTER, SECURITY_TESTER)),
    DEFECT_VERIFY(project(CONTRIBUTOR).capability(TESTER, SECURITY_TESTER)),
    /** The Owner's decisions on defects: deferral and risk acceptance (FR-DEF-005), triage, reopening those. */
    DEFECT_OWNER_DECIDE(project(OWNER).adminMay(ACT)),

    // Security testing -------------------------------------------------------------------------
    SECURITY_READ(project(VIEWER).adminMay(READ)),
    SECURITY_TESTER_RUN(project(CONTRIBUTOR).capability(SECURITY_TESTER).cloud(SOURCE_CODE)),
    THREAT_MODEL(project(CONTRIBUTOR).capability(SECURITY_TESTER)),
    SCAN_SANDBOX_TARGET(project(CONTRIBUTOR).capability(SECURITY_TESTER)),
    SCAN_EXTERNAL_TARGET(project(CONTRIBUTOR).capability(SECURITY_TESTER).destructiveOperation()),
    SECURITY_REVIEW(project(CONTRIBUTOR).capability(SECURITY_TESTER)),
    FINDING_TRIAGE(project(CONTRIBUTOR).capability(SECURITY_TESTER)),

    // Documents and traceability ---------------------------------------------------------------
    DOCUMENTATION_RUN(project(CONTRIBUTOR).capability(DOCUMENTATION).cloud(SOURCE_CODE)),
    DOCUMENT_GENERATE(project(CONTRIBUTOR).capability(ARCHITECT, TESTER, SECURITY_TESTER, DOCUMENTATION)),
    GENERATED_DOCUMENT_READ(project(VIEWER).adminMay(READ)),
    TRACEABILITY_READ(project(VIEWER).adminMay(READ)),
    TRACE_LINK_MANAGE(project(CONTRIBUTOR)),
    DOCUMENT_TEMPLATE_MANAGE(admin()),

    // Release ----------------------------------------------------------------------------------
    RELEASE_READ(project(VIEWER).adminMay(READ)),
    RELEASE_PREPARE(project(CONTRIBUTOR)),
    RELEASE_DEVIATION_RECORD(project(OWNER).adminMay(ACT)),
    RELEASE_APPROVE(project(OWNER).adminMay(ACT));

    private final OperationSpec spec;

    Operation(OperationSpec spec) {
        this.spec = spec;
    }

    public OperationSpec spec() {
        return spec;
    }
}
