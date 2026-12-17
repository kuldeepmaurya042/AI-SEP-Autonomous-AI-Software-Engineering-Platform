package com.aisep.release.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * Everything the release criteria are evaluated on, read from the owning modules at one moment.
 * The evaluator decides only from these records; nothing is inferred.
 */
public record ReleaseInputs(
        String projectState,
        Set<String> targetScope,
        @Nullable String head,
        @Nullable Baseline baseline,
        Architecture architecture,
        Execution execution,
        List<Run> builds,
        List<Case> cases,
        Security security,
        List<Issue> openDefects,
        List<Document> documents,
        List<Trace> trace,
        Set<String> deviations,
        @Nullable Verification verification,
        @Nullable Candidate candidate,
        boolean testingApprovalRequired,
        boolean testingApproved) {

    public static final List<String> STAGES = List.of("ARCHITECTURE", "DEVELOPMENT", "TESTING", "SECURITY_REVIEW", "DOCUMENTATION");

    public ReleaseInputs {
        targetScope = Set.copyOf(targetScope);
        builds = List.copyOf(builds);
        cases = List.copyOf(cases);
        openDefects = List.copyOf(openDefects);
        documents = List.copyOf(documents);
        trace = List.copyOf(trace);
        deviations = Set.copyOf(deviations);
    }

    public record Requirement(String key, String type, String priority) {}

    public record Baseline(UUID id, int number, String contentHash, List<Requirement> requirements) {
        public Baseline {
            requirements = List.copyOf(requirements);
        }
    }

    /** The architecture package and whether its approval is required and given for its current hash. */
    public record Architecture(int artifacts, String packageHash, boolean approvalRequired, boolean approved,
            List<String> openChangeRequests) {
        public Architecture {
            openChangeRequests = List.copyOf(openChangeRequests);
        }
    }

    public record Task(String key, String title, String stage, String kind, String status) {}

    public record Execution(String state, Map<String, String> stages, List<Task> tasks) {
        public Execution {
            stages = Map.copyOf(stages);
            tasks = List.copyOf(tasks);
        }
    }

    public record Run(UUID id, String kind, String status, @Nullable String outcome, @Nullable Integer exitCode,
            @Nullable String commitSha, Instant createdAt) {
        public boolean succeeded() {
            return "FINISHED".equals(status) && "EXITED".equals(outcome) && exitCode != null && exitCode == 0;
        }
    }

    public record Case(String key, String title, boolean nonFunctional, String executionMode, List<String> requirementKeys,
            @Nullable String latestStatus, @Nullable String latestLabel, @Nullable String latestCommit,
            @Nullable UUID latestExecutionId, @Nullable String nfrResult) {
        public Case {
            requirementKeys = List.copyOf(requirementKeys);
        }
    }

    public record Tool(String tool, boolean ran, @Nullable String reason, @Nullable UUID scanId) {}

    public record Security(boolean scopeConfirmed, @Nullable Integer scopeVersion, List<Tool> tools,
            List<String> blockingFindings) {
        public Security {
            tools = List.copyOf(tools);
            blockingFindings = List.copyOf(blockingFindings);
        }
    }

    public record Issue(String key, String title, String severity, String status) {}

    public record Document(String type, String number, UUID documentId, UUID versionId, int version, String status,
            @Nullable String commitSha, int missingEvidence) {}

    /** One baselined requirement and the test cases traced to it. */
    public record Trace(String requirement, List<String> testCases) {
        public Trace {
            testCases = List.copyOf(testCases);
        }
    }

    /** The latest deployment verification at the head commit. */
    public record Verification(UUID runId, String commitSha, UUID guideVersionId, Run run) {}

    public record Candidate(UUID id, String key, String status, String commitSha, @Nullable String manifestSha256,
            @Nullable String packageSha256) {}
}
