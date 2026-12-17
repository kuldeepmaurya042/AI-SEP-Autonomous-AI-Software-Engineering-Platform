package com.aisep.project.domain;

import static com.aisep.project.api.ProjectState.ARCHIVED;
import static com.aisep.project.api.ProjectState.BASELINE_PENDING;
import static com.aisep.project.api.ProjectState.FROZEN;
import static com.aisep.project.api.ProjectState.IN_PROGRESS;
import static com.aisep.project.api.ProjectState.READY_FOR_RELEASE;

import com.aisep.access.api.Operation;
import com.aisep.project.api.ProjectState;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The project states in which each project operation is allowed (SRS 4.4 step 7, SDD 5.3 "Allowed
 * states"). Every project-scoped operation has an explicit entry; a test fails if one is missing.
 *
 * <ul>
 *   <li>Reading is allowed in every state, archived and frozen included.
 *   <li>An archived project is read-only: only restore and hard delete act on it.
 *   <li>A frozen project blocks agent execution and work on content (FR-PRJ-007); reading, member
 *       management and administrative reassignment stay possible.
 * </ul>
 */
public final class OperationStates {

    private static final Set<ProjectState> ALL = EnumSet.allOf(ProjectState.class);
    private static final Set<ProjectState> ACTIVE = EnumSet.complementOf(EnumSet.of(FROZEN, ARCHIVED));
    private static final Set<ProjectState> NOT_FROZEN = EnumSet.complementOf(EnumSet.of(FROZEN));
    private static final Set<ProjectState> NOT_ARCHIVED = EnumSet.complementOf(EnumSet.of(ARCHIVED));
    private static final Set<ProjectState> PRE = ProjectState.PRE_BASELINE;
    private static final Set<ProjectState> POST = ProjectState.POST_BASELINE;
    private static final Set<ProjectState> ANALYST = EnumSet.of(ProjectState.DRAFT, ProjectState.ANALYSIS,
            ProjectState.CLARIFICATION);

    private static final Map<Operation, Set<ProjectState>> RULES = new EnumMap<>(Operation.class);

    private static void rule(Set<ProjectState> states, Operation... operations) {
        for (Operation op : operations) {
            if (RULES.put(op, Set.copyOf(states)) != null) {
                throw new IllegalStateException("Duplicate state rule for " + op);
            }
        }
    }

    static {
        rule(ALL, Operation.PROJECT_READ, Operation.MEMBER_READ, Operation.PROJECT_EVENTS_STREAM, Operation.OPTIN_READ,
                Operation.APPROVAL_READ, Operation.DOCUMENT_READ, Operation.REQUIREMENT_READ, Operation.BASELINE_EXPORT,
                Operation.PLAN_READ, Operation.AGENT_SESSION_READ, Operation.JOB_READ, Operation.SOURCE_READ,
                Operation.RUN_LOG_READ, Operation.TEST_READ, Operation.DEFECT_READ, Operation.SECURITY_READ,
                Operation.GENERATED_DOCUMENT_READ, Operation.TRACEABILITY_READ, Operation.RELEASE_READ);
        rule(EnumSet.of(ARCHIVED), Operation.PROJECT_RESTORE, Operation.PROJECT_HARD_DELETE);
        rule(NOT_ARCHIVED, Operation.PROJECT_ARCHIVE, Operation.MEMBER_MANAGE, Operation.OWNERSHIP_REASSIGN,
                Operation.JOB_CONTROL);
        rule(ACTIVE, Operation.PROJECT_UPDATE, Operation.PROJECT_SETTINGS_UPDATE, Operation.OWNERSHIP_TRANSFER_PROPOSE,
                Operation.OPTIN_REQUEST,
                Operation.DOCUMENT_UPLOAD, Operation.REPO_CONFIGURE, Operation.REPO_IMPORT);
        // Authorizations are also needed for archived projects (hard delete), never while frozen.
        rule(NOT_FROZEN, Operation.DESTRUCTIVE_REQUEST, Operation.DESTRUCTIVE_APPROVE);
        rule(PRE, Operation.REQUIREMENT_EDIT, Operation.CLARIFICATION_ANSWER);
        rule(ANALYST, Operation.ANALYST_RUN);
        // Checkpoints are decided while a baseline waits and after baseline (change requests, later
        // checkpoints); the approval request itself says what is decided (D-109).
        Set<ProjectState> decide = EnumSet.of(BASELINE_PENDING);
        decide.addAll(POST);
        rule(decide, Operation.CHECKPOINT_DECIDE);
        rule(POST, Operation.CHANGE_REQUEST_CREATE, Operation.PLAN_CREATE, Operation.EXECUTION_CONTROL,
                Operation.ARCHITECTURE_RUN, Operation.BUILD_RUN, Operation.SANDBOX_RUN, Operation.TEST_ENV_DEPLOY,
                Operation.TESTER_RUN, Operation.TEST_DESIGN, Operation.TEST_EXECUTE, Operation.TEST_MANUAL_RECORD,
                Operation.DEFECT_RAISE, Operation.DEFECT_VERIFY, Operation.DEFECT_FIX, Operation.DEFECT_OWNER_DECIDE,
                Operation.SECURITY_TESTER_RUN, Operation.THREAT_MODEL, Operation.SCAN_SANDBOX_TARGET,
                Operation.SCAN_EXTERNAL_TARGET, Operation.SECURITY_REVIEW, Operation.FINDING_TRIAGE,
                Operation.DOCUMENTATION_RUN, Operation.DOCUMENT_GENERATE, Operation.TRACE_LINK_MANAGE, Operation.RELEASE_PREPARE,
                Operation.RELEASE_DEVIATION_RECORD);
        rule(EnumSet.of(IN_PROGRESS), Operation.DEVELOPER_RUN, Operation.DEV_PLAN_SUBMIT, Operation.CODE_WRITE,
                Operation.GIT_COMMIT, Operation.GIT_PUSH_FEATURE, Operation.GIT_PUSH_PROTECTED, Operation.GIT_FORCE_PUSH,
                Operation.GIT_BRANCH_DELETE);
        rule(EnumSet.of(READY_FOR_RELEASE), Operation.RELEASE_APPROVE);
    }

    private OperationStates() {}

    /** The allowed states, or empty when the operation has no rule (it is then never allowed). */
    public static Optional<Set<ProjectState>> allowed(Operation operation) {
        return Optional.ofNullable(RULES.get(operation));
    }

    public static boolean allows(Operation operation, ProjectState state) {
        return allowed(operation).map(s -> s.contains(state)).orElse(false);
    }
}
