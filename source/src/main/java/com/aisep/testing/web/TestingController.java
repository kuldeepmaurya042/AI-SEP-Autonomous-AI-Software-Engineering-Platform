package com.aisep.testing.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.identity.api.CurrentUser;
import com.aisep.shared.Errors;
import com.aisep.testing.application.CoverageService;
import com.aisep.testing.application.TestAssetService;
import com.aisep.testing.application.TestRunService;
import com.aisep.testing.application.TestService;
import com.aisep.testing.infrastructure.JdbcTestStore.AssetRow;
import com.aisep.testing.infrastructure.JdbcTestStore.CaseVersionRow;
import com.aisep.testing.infrastructure.JdbcTestStore.CurrentCase;
import com.aisep.testing.infrastructure.JdbcTestStore.ExecutionRow;
import com.aisep.testing.infrastructure.JdbcTestStore.PlanRow;
import com.aisep.testing.infrastructure.JdbcTestStore.SuiteRow;
import com.aisep.testing.infrastructure.JdbcTestStore.TestRunRow;
import com.aisep.testing.infrastructure.JdbcTestStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Test management API (SDD 13.3, Testing row). */
@RestController
class TestingController {

    record PlanRequest(@Size(max = 300) String title, @Nullable @Size(max = 100_000) String objective, @Nullable @Size(max = 100_000) String scope) {}

    record TargetBody(@Size(max = 300) String requirementKey, @Size(max = 300) String metric, @Size(max = 64) String operator, BigDecimal value) {}

    record CaseRequest(@Nullable @Size(max = 300) String planKey, @Size(max = 300) String title, @Size(max = 500) List<String> requirementKeys, @Size(max = 64) String category, @Size(max = 100_000) String objective,
            @Nullable @Size(max = 100_000) String preconditions, @Nullable @Size(max = 10_000) String environment, @Nullable @Size(max = 100_000) String testData, @Size(max = 500) List<String> steps,
            @Size(max = 100_000) String expected, @Size(max = 64) String executionMode, @Nullable @Size(max = 300) String automationRef, @Nullable @Size(max = 50) List<String> tags,
            @Nullable @Valid TargetBody nfrTarget, @Nullable @Size(max = 2000) String changeNote, @Nullable Integer expectedVersion) {}

    record ManualResultRequest(@Size(max = 64) String status, @Nullable @Size(max = 100_000) String actual, @Nullable @Size(max = 10_000) String environment, @Nullable @Size(max = 300) String commitSha,
            @Nullable UUID corrects) {}

    record SuiteRequest(@Size(max = 300) String name, @Size(max = 50) List<String> tags, @Size(max = 64) String runner, @Nullable @Size(max = 300) String environmentAsset,
            @Nullable Integer expectedVersion) {}

    record AssetRequest(@Size(max = 1_048_576) String content, @Nullable @Size(max = 2000) String changeNote,
            @Nullable Integer expectedVersion) {}

    record LatestView(String status, String label, String environment, Instant executedAt) {}

    record CaseView(UUID id, String key, UUID planId, String status, int version, String title, JsonNode requirementKeys,
            String category, String objective, String preconditions, String environment, String testData, JsonNode steps,
            String expected, String executionMode, @Nullable String automationRef, JsonNode tags, @Nullable JsonNode nfrTarget,
            String changeNote, @Nullable UUID agentSessionId, Instant updatedAt, @Nullable LatestView latest) {}

    record VersionView(int version, String title, JsonNode requirementKeys, String category, String objective,
            String preconditions, String environment, String testData, JsonNode steps, String expected, String executionMode,
            @Nullable String automationRef, JsonNode tags, @Nullable JsonNode nfrTarget, String changeNote, UUID createdBy,
            @Nullable UUID agentSessionId, Instant createdAt) {}

    record ExecutionView(UUID id, UUID caseVersionId, String status, String label, String environment, String executorType,
            @Nullable UUID executedBy, String actual, JsonNode evidence, @Nullable JsonNode measurements,
            @Nullable String nfrResult, @Nullable String commitSha, String purpose, @Nullable UUID sandboxRunId,
            @Nullable UUID testRunId, @Nullable UUID agentSessionId, Instant executedAt, @Nullable UUID corrects) {}

    record SuiteView(UUID id, String key, String name, JsonNode tags, String runner, @Nullable String environmentAsset,
            Instant updatedAt, int version) {}

    record RunView(UUID id, @Nullable UUID suiteId, UUID sandboxRunId, UUID jobId, String runner, JsonNode selectedCases,
            @Nullable JsonNode environment, String purpose, UUID requestedBy, @Nullable UUID agentSessionId, String status,
            @Nullable JsonNode summary, Instant createdAt, @Nullable Instant ingestedAt) {}

    record AssetView(String path, int version, @Nullable String sha256, long sizeBytes, boolean deleted, String changeNote,
            UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    private final TestService tests;
    private final TestAssetService assets;
    private final TestRunService runs;
    private final CoverageService coverage;
    private final JsonMapper json;

    TestingController(TestService tests, TestAssetService assets, TestRunService runs, CoverageService coverage,
            JsonMapper json) {
        this.tests = tests;
        this.assets = assets;
        this.runs = runs;
        this.coverage = coverage;
        this.json = json;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    private @Nullable JsonNode node(@Nullable String s) {
        return s == null ? null : json.readTree(s);
    }

    private CaseView view(CurrentCase c, @Nullable ExecutionRow latest) {
        CaseVersionRow v = c.version();
        return new CaseView(c.testCase().id(), c.testCase().caseKey(), c.testCase().planId(), c.testCase().status(), v.versionNo(),
                v.title(), json.readTree(v.requirementKeysJson()), v.category(), v.objective(), v.preconditions(), v.environment(),
                v.testData(), json.readTree(v.stepsJson()), v.expected(), v.executionMode(), v.automationRef(),
                json.readTree(v.tagsJson()), node(v.nfrTargetJson()), v.changeNote(), v.agentSessionId(), c.testCase().updatedAt(),
                latest == null ? null : new LatestView(latest.status(), latest.label(), latest.environment(), latest.executedAt()));
    }

    private VersionView view(CaseVersionRow v) {
        return new VersionView(v.versionNo(), v.title(), json.readTree(v.requirementKeysJson()), v.category(), v.objective(),
                v.preconditions(), v.environment(), v.testData(), json.readTree(v.stepsJson()), v.expected(), v.executionMode(),
                v.automationRef(), json.readTree(v.tagsJson()), node(v.nfrTargetJson()), v.changeNote(), v.createdBy(),
                v.agentSessionId(), v.createdAt());
    }

    private ExecutionView view(ExecutionRow e) {
        return new ExecutionView(e.id(), e.caseVersionId(), e.status(), e.label(), e.environment(), e.executorType(),
                e.executedBy(), e.actual(), json.readTree(e.evidenceJson()), node(e.measurementsJson()), e.nfrResult(),
                e.commitSha(), e.purpose(), e.sandboxRunId(), e.testRunId(), e.agentSessionId(), e.executedAt(), e.corrects());
    }

    private SuiteView view(SuiteRow s) {
        return new SuiteView(s.id(), s.suiteKey(), s.name(), json.readTree(s.tagsJson()), s.runner(), s.environmentAsset(),
                s.updatedAt(), s.version());
    }

    private RunView view(TestRunRow r) {
        return new RunView(r.id(), r.suiteId(), r.sandboxRunId(), r.jobId(), r.runner(), json.readTree(r.selectedCasesJson()),
                node(r.environmentJson()), r.purpose(), r.requestedBy(), r.agentSessionId(), r.status(), node(r.summaryJson()),
                r.createdAt(), r.ingestedAt());
    }

    private static AssetView view(AssetRow a) {
        return new AssetView(a.path(), a.versionNo(), a.sha256(), a.sizeBytes(), a.deleted(), a.changeNote(), a.createdBy(),
                a.agentSessionId(), a.createdAt());
    }

    private static TestService.CaseInput input(@Nullable String key, CaseRequest r) {
        TestService.Target target = r.nfrTarget() == null ? null : new TestService.Target(r.nfrTarget().requirementKey(),
                r.nfrTarget().metric(), r.nfrTarget().operator(), r.nfrTarget().value());
        return new TestService.CaseInput(key, r.title(), r.requirementKeys(), r.category(), r.objective(), r.preconditions(),
                r.environment(), r.testData(), r.steps(), r.expected(), r.executionMode(), r.automationRef(), r.tags(), target,
                r.changeNote());
    }

    // Plans and cases ----------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/test-plans")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    List<PlanRow> plans(@PathVariable UUID id) {
        return tests.plans(id);
    }

    @PostMapping("/api/v1/projects/{id}/test-plans")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.TEST_DESIGN, projectIdParam = "id")
    PlanRow createPlan(@PathVariable UUID id, @Valid @RequestBody PlanRequest body) {
        return tests.createPlan(me(), id, body.title(), body.objective(), body.scope(), null);
    }

    @GetMapping("/api/v1/projects/{id}/test-cases")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    List<CaseView> cases(@PathVariable UUID id) {
        Map<UUID, ExecutionRow> latest = tests.latestResults(id);
        return tests.cases(id).stream().map(c -> view(c, latest.get(c.testCase().id()))).toList();
    }

    @PostMapping("/api/v1/projects/{id}/test-cases")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.TEST_DESIGN, projectIdParam = "id")
    Map<String, Object> createCase(@PathVariable UUID id, @Valid @RequestBody CaseRequest body) {
        List<String> saved = tests.submitCases(me(), id, body.planKey(), List.of(input(null, body)), null);
        return Map.of("saved", saved);
    }

    @GetMapping("/api/v1/test-cases/{caseId}")
    @RequiresAccess(value = Operation.TEST_READ, resourceType = "test-case", resourceIdParam = "caseId")
    Map<String, Object> testCase(@PathVariable UUID caseId) {
        CurrentCase c = tests.testCase(caseId);
        List<ExecutionRow> executions = tests.executions(caseId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("case", view(c, executions.stream().filter(e -> !"AI-HEURISTIC".equals(e.label())).findFirst().orElse(null)));
        m.put("versions", tests.versions(caseId).stream().map(this::view).toList());
        m.put("executions", executions.stream().map(this::view).toList());
        return m;
    }

    @PutMapping("/api/v1/test-cases/{caseId}")
    @RequiresAccess(value = Operation.TEST_DESIGN, resourceType = "test-case", resourceIdParam = "caseId")
    Map<String, Object> updateCase(@PathVariable UUID caseId, @Valid @RequestBody CaseRequest body) {
        CurrentCase c = tests.testCase(caseId);
        List<String> saved = tests.updateCase(me(), caseId, required(body.expectedVersion()), input(c.testCase().caseKey(), body));
        return Map.of("saved", saved);
    }

    @PostMapping("/api/v1/test-cases/{caseId}/retire")
    @RequiresAccess(value = Operation.TEST_DESIGN, resourceType = "test-case", resourceIdParam = "caseId")
    Map<String, String> retire(@PathVariable UUID caseId) {
        tests.retire(me(), caseId);
        return Map.of("status", "RETIRED");
    }

    @PostMapping("/api/v1/test-cases/{caseId}/executions")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.TEST_MANUAL_RECORD, resourceType = "test-case", resourceIdParam = "caseId")
    ExecutionView recordManual(@PathVariable UUID caseId, @Valid @RequestBody ManualResultRequest body) {
        return view(tests.recordManual(me(), caseId, body.status(), body.actual(), body.environment(),
                body.commitSha(), body.corrects()));
    }

    // Suites and runs ----------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/test-suites")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    List<SuiteView> suites(@PathVariable UUID id) {
        return tests.suites(id).stream().map(this::view).toList();
    }

    @PostMapping("/api/v1/projects/{id}/test-suites")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.TEST_DESIGN, projectIdParam = "id")
    SuiteView createSuite(@PathVariable UUID id, @Valid @RequestBody SuiteRequest body) {
        return view(tests.saveSuite(me(), id, null, body.name(), body.tags(), body.runner(), body.environmentAsset(),
                null));
    }

    @PutMapping("/api/v1/projects/{id}/test-suites/{key}")
    @RequiresAccess(value = Operation.TEST_DESIGN, projectIdParam = "id")
    SuiteView updateSuite(@PathVariable UUID id, @PathVariable String key, @Valid @RequestBody SuiteRequest body) {
        return view(tests.saveSuite(me(), id, key, body.name(), body.tags(), body.runner(), body.environmentAsset(),
                null, required(body.expectedVersion())));
    }

    @PostMapping("/api/v1/projects/{id}/test-suites/{key}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresAccess(value = Operation.TEST_EXECUTE, projectIdParam = "id")
    TestRunService.SuiteRunStarted runSuite(@PathVariable UUID id, @PathVariable String key,
            @RequestHeader(value = "Idempotency-Key", required = false) @Nullable String idempotencyKey) {
        return runs.runSuite(me(), id, key, null, null, null, "MANUAL", null, null, idempotencyKey);
    }

    @GetMapping("/api/v1/projects/{id}/test-suite-runs")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    List<RunView> suiteRuns(@PathVariable UUID id) {
        return runs.runs(id).stream().map(this::view).toList();
    }

    @GetMapping("/api/v1/projects/{id}/test-suite-runs/{runId}")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    Map<String, Object> suiteRun(@PathVariable UUID id, @PathVariable UUID runId) {
        TestRunRow r = runs.runs(id).stream().filter(x -> x.id().equals(runId)).findFirst()
                .orElseThrow(() -> new Errors.NotFound("The test run"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run", view(r));
        m.put("executions", runs.executionsOfRun(runId).stream().map(this::view).toList());
        return m;
    }

    @GetMapping("/api/v1/projects/{id}/coverage")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    CoverageService.Coverage coverage(@PathVariable UUID id) {
        return coverage.coverage(id);
    }

    @GetMapping("/api/v1/projects/{id}/test-report")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    Map<String, Object> report(@PathVariable UUID id) {
        return coverage.report(id);
    }

    // Test assets --------------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/test-assets")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    List<AssetView> assets(@PathVariable UUID id) {
        return assets.current(id).stream().map(TestingController::view).toList();
    }

    @GetMapping("/api/v1/projects/{id}/test-assets/history")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    List<AssetView> assetHistory(@PathVariable UUID id, @RequestParam String path) {
        return assets.history(id, path).stream().map(TestingController::view).toList();
    }

    @GetMapping("/api/v1/projects/{id}/test-assets/content")
    @RequiresAccess(value = Operation.TEST_READ, projectIdParam = "id")
    Map<String, Object> assetContent(@PathVariable UUID id, @RequestParam String path,
            @RequestParam(required = false) @Nullable Integer version) {
        TestAssetService.VersionedContent v = assets.readVersion(id, path, version);
        return Map.of("path", path, "content", v.content(), "version", v.version());
    }

    @PutMapping("/api/v1/projects/{id}/test-assets/content")
    @RequiresAccess(value = Operation.TEST_DESIGN, projectIdParam = "id")
    Map<String, Object> writeAsset(@PathVariable UUID id, @RequestParam String path, @Valid @RequestBody AssetRequest body) {
        return Map.of("path", path, "version", assets.write(me(), id, path, body.content(), body.changeNote(), null,
                required(body.expectedVersion())));
    }

    @DeleteMapping("/api/v1/projects/{id}/test-assets/content")
    @RequiresAccess(value = Operation.TEST_DESIGN, projectIdParam = "id")
    Map<String, Object> deleteAsset(@PathVariable UUID id, @RequestParam String path) {
        assets.delete(me(), id, path, null);
        return Map.of("path", path, "deleted", true);
    }

    // Resolvers ----------------------------------------------------------------------------------------

    private static Optional<UUID> parse(String raw, Function<UUID, Optional<UUID>> lookup) {
        try {
            return lookup.apply(UUID.fromString(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Component
    static class TestCaseResolver implements ProjectResolver {
        private final JdbcTestStore store;

        TestCaseResolver(JdbcTestStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "test-case";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            return parse(resourceId, store::projectOfCase);
        }
    }

    /** A person's edit names the version it changes (NFR-REL-04). */
    private static int required(@Nullable Integer expectedVersion) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw new com.aisep.shared.Errors.BadRequest("EXPECTED_VERSION_REQUIRED",
                    "Send expectedVersion: the version you opened (0 for something new).");
        }
        return expectedVersion;
    }
}
