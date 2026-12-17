package com.aisep.requirements.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.agent.api.AgentSessions;
import com.aisep.identity.api.CurrentUser;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.requirements.application.AnalysisService;
import com.aisep.requirements.application.BaselineService;
import com.aisep.requirements.application.ClarificationService.QuestionView;
import com.aisep.requirements.application.ClarificationService;
import com.aisep.requirements.application.RequirementService;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.BaselineRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.ChangeRequestRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.Current;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.RegisterRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.VersionRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Requirements API (SDD 13.2 "Requirements"). */
@RestController
class RequirementController {

    record RequirementView(UUID id, String key, String type, String status, int version, String text, String priority,
            String acceptanceCriteria, JsonNode sourceRefs, String rationale, String changeNote, UUID createdBy,
            @Nullable UUID agentSessionId, Instant createdAt, Instant updatedAt) {}

    record VersionView(int version, String type, String status, String text, String priority, String acceptanceCriteria,
            JsonNode sourceRefs, String changeNote, UUID createdBy, @Nullable UUID agentSessionId, Instant createdAt) {}

    record CreateRequest(@NotBlank @Size(max = 64) String type, @NotBlank @Size(max = 10_000) String text, @NotBlank @Size(max = 64) String priority,
            @Nullable @Size(max = 10_000) String acceptanceCriteria, @Nullable @Size(max = 200) List<Map<String, Object>> sourceRefs,
            @Nullable @Size(max = 5000) String rationale) {}

    record EditRequest(int expectedVersion, @Nullable @Size(max = 64) String type, @Nullable @Size(max = 10_000) String text,
            @Nullable @Size(max = 64) String priority, @Nullable @Size(max = 10_000) String acceptanceCriteria, @Nullable @Size(max = 64) String status,
            @Nullable @Size(max = 2000) String changeNote) {}

    record AnalysisRequest(@NotNull AnalysisService.Mode mode, @Nullable @Size(max = 5000) String instructions) {}

    record QuestionDto(UUID id, String key, String round, String category, @Nullable String lens, String text,
            String reason, String impact, String priority, List<String> suggestedAnswers, List<String> relatedRequirementKeys,
            String status, @Nullable String parentKey, @Nullable String duplicateOfKey, @Nullable AnswerDto answer) {}

    record AnswerDto(String answerText, List<String> selectedOptions, boolean asAssumption, boolean finalAnswer,
            UUID answeredBy, Instant answeredAt) {}

    record AnswerRequest(@NotNull @Size(max = 20_000) String answerText, @Nullable @Size(max = 50) List<String> selectedOptions,
            boolean asAssumption, boolean finalAnswer) {}

    record DraftRequest(@Nullable @Size(max = 5000) String summary) {}

    record BaselineView(UUID id, int baselineNo, String status, String contentHash, String summary, @Nullable UUID approvalId,
            @Nullable UUID changeRequestId, Instant createdAt, @Nullable Instant decidedAt, int items) {}

    record BaselineItem(String key, String type, String priority, String status, String text, String acceptanceCriteria,
            int version) {}

    record BaselineDetail(BaselineView baseline, List<BaselineItem> requirements, JsonNode registers) {}

    record RegisterRequest(@NotBlank @Size(max = 64) String register, @NotBlank @Size(max = 5000) String text,
            @Nullable @Size(max = 50) Map<String, Object> attributes) {}

    record ChangeRequestBody(@NotBlank @Size(max = 300) String title, @Size(max = 10_000) String description,
            @NotNull @Size(max = 500) List<BaselineService.@jakarta.validation.Valid Change> changes) {}

    private final RequirementService requirements;
    private final ClarificationService clarification;
    private final BaselineService baselines;
    private final AnalysisService analysis;
    private final JdbcRequirementStore store;
    private final ProjectDirectory projects;
    private final JsonMapper json;
    private final com.aisep.requirements.application.BaselineExporter exports;

    RequirementController(RequirementService requirements, ClarificationService clarification, BaselineService baselines,
            AnalysisService analysis, JdbcRequirementStore store, ProjectDirectory projects, JsonMapper json,
            com.aisep.requirements.application.BaselineExporter exports) {
        this.requirements = requirements;
        this.clarification = clarification;
        this.baselines = baselines;
        this.analysis = analysis;
        this.store = store;
        this.projects = projects;
        this.json = json;
        this.exports = exports;
    }

    private static UUID actor() {
        return CurrentUser.require().userId();
    }

    private RequirementView view(Current c) {
        VersionRow v = c.version();
        return new RequirementView(c.requirement().id(), c.requirement().reqKey(), c.requirement().type(),
                c.requirement().status(), v.versionNo(), v.text(), v.priority(), v.acceptanceCriteria(),
                json.readTree(v.sourceRefsJson()), v.rationale(), v.changeNote(), v.createdBy(), v.agentSessionId(),
                c.requirement().createdAt(), c.requirement().updatedAt());
    }

    // Requirements ----------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/requirements")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<RequirementView> list(@PathVariable UUID id) {
        return requirements.list(id).stream().map(this::view).toList();
    }

    @PostMapping("/api/v1/projects/{id}/requirements")
    @RequiresAccess(value = Operation.REQUIREMENT_EDIT, projectIdParam = "id")
    ResponseEntity<RequirementView> create(@PathVariable UUID id, @Valid @RequestBody CreateRequest body) {
        Current c = requirements.create(actor(), id, new RequirementService.NewRequirement(body.type(), body.text(),
                body.priority(), body.acceptanceCriteria() == null ? "" : body.acceptanceCriteria(),
                body.sourceRefs() == null ? List.of() : body.sourceRefs(), body.rationale() == null ? "" : body.rationale()),
                null, "CONFIRMED", false);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(c));
    }

    @GetMapping("/api/v1/requirements/{reqId}")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, resourceType = "requirement", resourceIdParam = "reqId")
    RequirementView get(@PathVariable UUID reqId) {
        return view(requirements.get(reqId));
    }

    @PatchMapping("/api/v1/requirements/{reqId}")
    @RequiresAccess(value = Operation.REQUIREMENT_EDIT, resourceType = "requirement", resourceIdParam = "reqId")
    RequirementView edit(@PathVariable UUID reqId, @Valid @RequestBody EditRequest body) {
        return view(requirements.edit(actor(), reqId, new RequirementService.Edit(body.type(), body.text(), body.priority(),
                body.acceptanceCriteria(), body.status(), body.changeNote() == null ? "" : body.changeNote()),
                body.expectedVersion()));
    }

    @GetMapping("/api/v1/requirements/{reqId}/versions")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, resourceType = "requirement", resourceIdParam = "reqId")
    List<VersionView> versions(@PathVariable UUID reqId) {
        return requirements.versions(reqId).stream().map(v -> new VersionView(v.versionNo(), v.type(), v.status(), v.text(),
                v.priority(), v.acceptanceCriteria(), json.readTree(v.sourceRefsJson()), v.changeNote(), v.createdBy(),
                v.agentSessionId(), v.createdAt())).toList();
    }

    // Analysis and clarification ---------------------------------------------------------------------

    @PostMapping("/api/v1/projects/{id}/analysis")
    @RequiresAccess(value = Operation.ANALYST_RUN, projectIdParam = "id")
    ResponseEntity<AgentSessions.Started> analyse(@PathVariable UUID id, @Valid @RequestBody AnalysisRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(analysis.start(actor(), id, body.mode(), body.instructions(),
                key));
    }

    @GetMapping("/api/v1/projects/{id}/questionnaire")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<QuestionDto> questionnaire(@PathVariable UUID id) {
        Map<UUID, Integer> rounds = new java.util.HashMap<>();
        store.rounds(id).forEach(r -> rounds.put(r.id(), r.roundNo()));
        return clarification.questionnaire(id).stream().map(v -> question(v, rounds)).toList();
    }

    private QuestionDto question(QuestionView v, Map<UUID, Integer> rounds) {
        var q = v.question();
        Function<String, List<String>> strings = raw -> {
            List<String> list = new java.util.ArrayList<>();
            json.readTree(raw).forEach(n -> list.add(n.asString()));
            return list;
        };
        AnswerDto answer = v.answer() == null ? null : new AnswerDto(v.answer().answerText(),
                strings.apply(v.answer().selectedOptionsJson()), v.answer().asAssumption(), v.answer().finalAnswer(),
                v.answer().answeredBy(), v.answer().createdAt());
        return new QuestionDto(q.id(), q.questionKey(), "Round " + rounds.getOrDefault(q.roundId(), 0), q.category(), q.lens(),
                q.text(), q.reason(), q.impact(), q.priority(), strings.apply(q.suggestedAnswersJson()),
                strings.apply(q.relatedReqKeysJson()), q.status(), v.parentKey(), v.duplicateOfKey(), answer);
    }

    @PutMapping("/api/v1/questions/{questionId}/answer")
    @RequiresAccess(value = Operation.CLARIFICATION_ANSWER, resourceType = "question", resourceIdParam = "questionId")
    QuestionDto answer(@PathVariable UUID questionId, @Valid @RequestBody AnswerRequest body) {
        QuestionView v = clarification.answer(actor(), questionId, new ClarificationService.AnswerInput(body.answerText(),
                body.selectedOptions() == null ? List.of() : body.selectedOptions(), body.asAssumption(), body.finalAnswer()));
        Map<UUID, Integer> rounds = new java.util.HashMap<>();
        store.rounds(v.question().projectId()).forEach(r -> rounds.put(r.id(), r.roundNo()));
        return question(v, rounds);
    }

    // Registers ---------------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/registers")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<RegisterRow> registers(@PathVariable UUID id, @RequestParam(required = false) @Nullable String type) {
        return clarification.registers(id, type);
    }

    @GetMapping("/api/v1/projects/{id}/registers/{type}")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<RegisterRow> register(@PathVariable UUID id, @PathVariable String type) {
        return clarification.registers(id, type);
    }

    @PostMapping("/api/v1/projects/{id}/registers")
    @RequiresAccess(value = Operation.REQUIREMENT_EDIT, projectIdParam = "id")
    ResponseEntity<RegisterRow> addRegister(@PathVariable UUID id, @Valid @RequestBody RegisterRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(clarification.addRegister(actor(), id, body.register(),
                body.text(), body.attributes() == null ? Map.of() : body.attributes(), "USER", null));
    }

    // Baselines ---------------------------------------------------------------------------------------

    private BaselineView view(BaselineRow b) {
        return new BaselineView(b.id(), b.baselineNo(), b.status(), b.contentHash(), b.summary(), b.approvalId(),
                b.changeRequestId(), b.createdAt(), b.decidedAt(), store.baselineKeys(b.id()).size());
    }

    @PostMapping("/api/v1/projects/{id}/baseline-draft")
    @RequiresAccess(value = Operation.REQUIREMENT_EDIT, projectIdParam = "id")
    ResponseEntity<BaselineView> draft(@PathVariable UUID id, @Valid @RequestBody DraftRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(view(baselines.createDraft(actor(), id,
                body.summary() == null ? "" : body.summary())));
    }

    @GetMapping("/api/v1/projects/{id}/baselines")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<BaselineView> baselines(@PathVariable UUID id) {
        return baselines.baselines(id).stream().map(this::view).toList();
    }

    @GetMapping("/api/v1/baselines/{baselineId}")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, resourceType = "baseline", resourceIdParam = "baselineId")
    BaselineDetail baseline(@PathVariable UUID baselineId) {
        BaselineRow b = baselines.baseline(baselineId);
        List<BaselineItem> items = store.baselineEntries(baselineId).stream().map(e -> new BaselineItem(e.reqKey(),
                e.version().type(), e.version().priority(), e.version().status(), e.version().text(),
                e.version().acceptanceCriteria(), e.version().versionNo())).toList();
        return new BaselineDetail(view(b), items, json.readTree(b.registersJson()));
    }

    @GetMapping("/api/v1/baselines/{baselineId}/export")
    @RequiresAccess(value = Operation.BASELINE_EXPORT, resourceType = "baseline", resourceIdParam = "baselineId")
    ResponseEntity<byte[]> export(@PathVariable UUID baselineId, @RequestParam String format) {
        BaselineRow b = baselines.baseline(baselineId);
        String projectKey = projects.find(b.projectId()).orElseThrow().key();
        var export = exports.export(b, projectKey, format);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(export.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(export.filename()).build()
                        .toString())
                .header("X-Content-Type-Options", "nosniff").body(export.bytes());
    }

    // Change requests ---------------------------------------------------------------------------------

    @GetMapping("/api/v1/projects/{id}/change-requests")
    @RequiresAccess(value = Operation.REQUIREMENT_READ, projectIdParam = "id")
    List<ChangeRequestRow> changeRequests(@PathVariable UUID id) {
        return baselines.changeRequests(id);
    }

    @PostMapping("/api/v1/projects/{id}/change-requests")
    @RequiresAccess(value = Operation.CHANGE_REQUEST_CREATE, projectIdParam = "id")
    ResponseEntity<ChangeRequestRow> createChangeRequest(@PathVariable UUID id, @Valid @RequestBody ChangeRequestBody body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(baselines.createChangeRequest(actor(), id, body.title(),
                body.description() == null ? "" : body.description(), body.changes()));
    }

    // Resolvers (SEC-02) ------------------------------------------------------------------------------

    private static Optional<UUID> parse(String raw, Function<UUID, Optional<UUID>> lookup) {
        try {
            return lookup.apply(UUID.fromString(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Component
    static class RequirementResolver implements ProjectResolver {
        private final JdbcRequirementStore store;

        RequirementResolver(JdbcRequirementStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "requirement";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            return parse(resourceId, store::projectOf);
        }
    }

    @Component
    static class QuestionResolver implements ProjectResolver {
        private final JdbcRequirementStore store;

        QuestionResolver(JdbcRequirementStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "question";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            return parse(resourceId, store::projectOfQuestion);
        }
    }

    @Component
    static class BaselineResolver implements ProjectResolver {
        private final JdbcRequirementStore store;

        BaselineResolver(JdbcRequirementStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "baseline";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            return parse(resourceId, store::projectOfBaseline);
        }
    }
}
