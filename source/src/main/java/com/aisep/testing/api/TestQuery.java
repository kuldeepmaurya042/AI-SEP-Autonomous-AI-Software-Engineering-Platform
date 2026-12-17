package com.aisep.testing.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Test cases and executions for other modules (defects link to them and close on their evidence). */
public interface TestQuery {

    record CaseInfo(UUID id, UUID projectId, String key, String title, List<String> requirementKeys, List<String> steps,
            String expected, String environment) {}

    record ExecutionInfo(UUID id, UUID projectId, UUID caseId, String caseKey, String caseTitle, List<String> requirementKeys,
            String status, String label, String environment, String purpose, @Nullable UUID executedBy,
            @Nullable UUID sandboxRunId, @Nullable String commitSha, String actual, Instant executedAt) {}

    /**
     * An active test case with its latest result that counts as test evidence: AI heuristic reviews
     * and developer runs are left out (FR-AGT-006, ISS-11).
     */
    record CaseResult(String key, String title, String category, boolean nonFunctional, String executionMode,
            List<String> requirementKeys, @Nullable String latestStatus, @Nullable String latestLabel,
            @Nullable String latestCommit, @Nullable UUID latestExecutionId, @Nullable UUID latestRunId,
            @Nullable String nfrResult) {}

    /** Every active case of the project with its latest evidential result. */
    List<CaseResult> caseResults(UUID projectId);

    Optional<ExecutionInfo> execution(UUID executionId);

    Optional<CaseInfo> testCase(UUID caseId);

    Optional<CaseInfo> caseByKey(UUID projectId, String key);

    /** The latest execution of a case (any label), if any. */
    Optional<ExecutionInfo> latestExecution(UUID projectId, String caseKey);

    /** Executions of a case, newest first. */
    List<ExecutionInfo> executions(UUID projectId, String caseKey);
}
