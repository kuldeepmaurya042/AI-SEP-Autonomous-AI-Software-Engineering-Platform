package com.aisep.requirements.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.requirements.domain.AnalysisLens;
import com.aisep.requirements.domain.GapCategory;
import com.aisep.requirements.domain.QuestionSimilarity;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.AnswerRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.QuestionRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.RegisterRow;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.RoundRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Questionnaires, follow-ups, answers, assumptions and registers (FR-REQ-021..029, FR-REQ-032).
 */
@Service
public class ClarificationService {

    public static final Set<String> REGISTERS = Set.of("ASSUMPTION", "CONSTRAINT", "RISK", "OPEN_ISSUE");
    private static final Map<String, String> REGISTER_PREFIX = Map.of("ASSUMPTION", "A", "CONSTRAINT", "C", "RISK", "R",
            "OPEN_ISSUE", "OI");

    /** One question as submitted by the Analyst. {@code parentQuestionKey} is set for follow-ups. */
    public record NewQuestion(List<String> relatedRequirementKeys, String category, @Nullable String lens, String text,
            String reason, String impact, String priority, List<String> suggestedAnswers,
            @Nullable String parentQuestionKey) {}

    /** Coverage of one gap category or lens: COVERED or NOT_APPLICABLE with a note. */
    public record Coverage(String item, String status, String note) {}

    public record Submitted(int created, int duplicates, List<String> keys) {}

    public record AnswerInput(String answerText, List<String> selectedOptions, boolean asAssumption, boolean finalAnswer) {}

    public record QuestionView(QuestionRow question, @Nullable AnswerRow answer, @Nullable String duplicateOfKey,
            @Nullable String parentKey) {}

    private final JdbcRequirementStore store;
    private final ProjectDirectory projects;
    private final ProjectLifecycle lifecycle;
    private final AuditRecorder audit;
    private final DraftGuard drafts;
    private final JsonMapper json;
    private final Clock clock;

    ClarificationService(JdbcRequirementStore store, ProjectDirectory projects, ProjectLifecycle lifecycle,
            AuditRecorder audit, DraftGuard drafts, JsonMapper json, Clock clock) {
        this.store = store;
        this.projects = projects;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.drafts = drafts;
        this.json = json;
        this.clock = clock;
    }

    // Submissions ------------------------------------------------------------------------------------

    /**
     * Stores one consolidated questionnaire for the session (FR-REQ-023): every gap category and
     * every lens must be accounted for (FR-REQ-021, -022); questions equivalent to an existing one
     * are linked as duplicates instead of being asked again (FR-REQ-025).
     */
    @Transactional
    public Submitted submitQuestionnaire(UUID actor, UUID projectId, @Nullable UUID sessionId, List<Coverage> coverage,
            List<NewQuestion> questions) {
        Set<GapCategory> categories = EnumSet.noneOf(GapCategory.class);
        Set<AnalysisLens> lenses = EnumSet.noneOf(AnalysisLens.class);
        for (Coverage c : coverage) {
            if (!Set.of("COVERED", "NOT_APPLICABLE").contains(c.status())) {
                throw new Errors.BadRequest("COVERAGE_INVALID", "Coverage status is COVERED or NOT_APPLICABLE.");
            }
            if ("NOT_APPLICABLE".equals(c.status()) && c.note().isBlank()) {
                throw new Errors.BadRequest("COVERAGE_INVALID", c.item() + " is marked not applicable without a reason.");
            }
            // SECURITY is both a gap category and a lens; one entry accounts for both.
            boolean known = false;
            for (GapCategory g : GapCategory.values()) {
                if (g.name().equals(c.item())) {
                    categories.add(g);
                    known = true;
                }
            }
            for (AnalysisLens l : AnalysisLens.values()) {
                if (l.name().equals(c.item())) {
                    lenses.add(l);
                    known = true;
                }
            }
            if (!known) {
                throw new Errors.BadRequest("COVERAGE_INVALID", "Unknown gap category or lens " + c.item() + ".");
            }
        }
        Set<GapCategory> missing = EnumSet.allOf(GapCategory.class);
        missing.removeAll(categories);
        Set<AnalysisLens> missingLenses = EnumSet.allOf(AnalysisLens.class);
        missingLenses.removeAll(lenses);
        if (!missing.isEmpty() || !missingLenses.isEmpty()) {
            List<String> names = new ArrayList<>();
            missing.forEach(m -> names.add(m.name()));
            missingLenses.forEach(m -> names.add(m.name()));
            throw new Errors.BadRequest("COVERAGE_INCOMPLETE", "Account for every gap category and lens; missing: "
                    + String.join(", ", names) + ".");
        }
        for (NewQuestion q : questions) {
            if (q.parentQuestionKey() != null) {
                throw new Errors.BadRequest("FOLLOW_UP_IN_QUESTIONNAIRE", "Follow-up questions go to submit_followups.");
            }
        }
        Submitted result = storeRound(actor, projectId, sessionId, "QUESTIONNAIRE", coverage, questions);
        moveToClarification(projectId, actor);
        return result;
    }

    /** Follow-up questions to answers that created new ambiguity, linked to their parent (FR-REQ-027). */
    @Transactional
    public Submitted submitFollowUps(UUID actor, UUID projectId, @Nullable UUID sessionId, List<NewQuestion> questions) {
        if (questions.isEmpty()) {
            throw new Errors.BadRequest("NO_QUESTIONS", "Submit at least one follow-up question.");
        }
        for (NewQuestion q : questions) {
            if (q.parentQuestionKey() == null) {
                throw new Errors.BadRequest("PARENT_REQUIRED", "Each follow-up names its parent question.");
            }
            QuestionRow parent = store.questionByKey(projectId, q.parentQuestionKey())
                    .orElseThrow(() -> new Errors.BadRequest("PARENT_UNKNOWN", "Unknown question " + q.parentQuestionKey() + "."));
            if ("OPEN".equals(parent.status()) || "DUPLICATE".equals(parent.status())) {
                throw new Errors.BadRequest("PARENT_NOT_ANSWERED", q.parentQuestionKey() + " has no answer to follow up on.");
            }
        }
        Submitted result = storeRound(actor, projectId, sessionId, "FOLLOW_UP", List.of(), questions);
        moveToClarification(projectId, actor);
        return result;
    }

    private Submitted storeRound(UUID actor, UUID projectId, @Nullable UUID sessionId, String kind, List<Coverage> coverage,
            List<NewQuestion> questions) {
        if (sessionId != null && store.roundForSession(sessionId, kind).isPresent()) {
            throw new Errors.Conflict("ROUND_EXISTS", "This analysis session already submitted its "
                    + ("QUESTIONNAIRE".equals(kind) ? "questionnaire" : "follow-ups") + "; one consolidated set per round.");
        }
        Set<String> reqKeys = new java.util.HashSet<>();
        store.current(projectId).forEach(c -> reqKeys.add(c.requirement().reqKey()));
        Instant now = clock.instant();
        UUID roundId = Ids.newId();
        try {
            store.insertRound(new RoundRow(roundId, projectId, 0, kind, json.writeValueAsString(coverage), sessionId, actor, now));
        } catch (DuplicateKeyException e) {
            throw new Errors.Conflict("ROUND_EXISTS", "This analysis session already submitted this round.");
        }
        List<QuestionRow> existing = new ArrayList<>(store.questions(projectId));
        int created = 0, duplicates = 0;
        List<String> keys = new ArrayList<>();
        for (NewQuestion q : questions) {
            validate(q, reqKeys);
            Optional<QuestionRow> twin = existing.stream().filter(e -> !"DUPLICATE".equals(e.status()))
                    .filter(e -> QuestionSimilarity.equivalent(e.text(), q.text())).findFirst();
            UUID parent = q.parentQuestionKey() == null ? null
                    : store.questionByKey(projectId, q.parentQuestionKey()).orElseThrow().id();
            String key = "Q-" + String.format("%03d", store.nextKey(projectId, "Q"));
            QuestionRow row = new QuestionRow(Ids.newId(), projectId, roundId, key,
                    json.writeValueAsString(q.relatedRequirementKeys()), q.category(), q.lens(), q.text().trim(),
                    q.reason().trim(), q.impact().trim(), q.priority(), json.writeValueAsString(q.suggestedAnswers()), parent,
                    twin.map(QuestionRow::id).orElse(null), twin.isPresent() ? "DUPLICATE" : "OPEN", now, now);
            store.insertQuestion(row);
            existing.add(row);
            keys.add(key + (twin.isPresent() ? " (duplicate of " + twin.get().questionKey() + ")" : ""));
            if (twin.isPresent()) {
                duplicates++;
            } else {
                created++;
            }
        }
        Map<String, Object> target = new HashMap<>();
        target.put("kind", kind);
        target.put("questions", created);
        target.put("duplicates", duplicates);
        target.put("agentSessionId", sessionId == null ? "" : sessionId.toString());
        audit.record(AuditEvent.byUser(actor, "CLARIFICATION_ROUND_CREATED", projectId, target, AuditEvent.Outcome.SUCCESS));
        return new Submitted(created, duplicates, keys);
    }

    private static void validate(NewQuestion q, Set<String> reqKeys) {
        if (q.text().isBlank() || q.reason().isBlank() || q.impact().isBlank()) {
            throw new Errors.BadRequest("QUESTION_INCOMPLETE", "Each question needs text, reason and impact if unresolved.");
        }
        if (!Set.of("MANDATORY", "OPTIONAL").contains(q.priority())) {
            throw new Errors.BadRequest("PRIORITY_INVALID", "Question priority is MANDATORY or OPTIONAL.");
        }
        try {
            GapCategory.valueOf(q.category());
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("CATEGORY_INVALID", "Unknown gap category " + q.category() + ".");
        }
        if (q.lens() != null) {
            try {
                AnalysisLens.valueOf(q.lens());
            } catch (IllegalArgumentException e) {
                throw new Errors.BadRequest("LENS_INVALID", "Unknown lens " + q.lens() + ".");
            }
        }
        if (q.suggestedAnswers().size() > 8) {
            throw new Errors.BadRequest("TOO_MANY_OPTIONS", "Offer at most 8 suggested answers.");
        }
        for (String k : q.relatedRequirementKeys()) {
            if (!reqKeys.contains(k)) {
                throw new Errors.BadRequest("REQUIREMENT_UNKNOWN", "Unknown requirement " + k + ".");
            }
        }
    }

    private void moveToClarification(UUID projectId, UUID actor) {
        ProjectState state = projects.find(projectId).orElseThrow().state();
        if (state == ProjectState.ANALYSIS && store.questions(projectId).stream().anyMatch(q -> "OPEN".equals(q.status()))) {
            lifecycle.transition(projectId, ProjectState.ANALYSIS, ProjectState.CLARIFICATION, actor,
                    "Questions are waiting for answers");
        }
    }

    // Answers ---------------------------------------------------------------------------------------

    public List<QuestionView> questionnaire(UUID projectId) {
        List<QuestionRow> rows = store.questions(projectId);
        Map<UUID, String> keys = new HashMap<>();
        rows.forEach(r -> keys.put(r.id(), r.questionKey()));
        List<QuestionView> views = new ArrayList<>();
        for (QuestionRow r : rows) {
            views.add(new QuestionView(r, store.latestAnswer(r.id()).orElse(null),
                    r.duplicateOfId() == null ? null : keys.get(r.duplicateOfId()),
                    r.parentQuestionId() == null ? null : keys.get(r.parentQuestionId())));
        }
        return views;
    }

    /**
     * Saves an answer (FR-REQ-026). A draft keeps the question open; a final answer closes it. An
     * optional question may be accepted as an assumption, which adds an entry to the assumption
     * register; mandatory questions cannot be skipped (FR-REQ-028).
     */
    @Transactional
    public QuestionView answer(UUID actor, UUID questionId, AnswerInput input) {
        QuestionRow q = store.lockQuestion(questionId).orElseThrow(() -> new Errors.NotFound("The question"));
        if ("DUPLICATE".equals(q.status())) {
            throw new Errors.RuleViolation("QUESTION_IS_DUPLICATE", "Answer the original question instead.");
        }
        List<String> suggested = new ArrayList<>();
        json.readTree(q.suggestedAnswersJson()).forEach(n -> suggested.add(n.asString()));
        if (!suggested.containsAll(input.selectedOptions())) {
            throw new Errors.BadRequest("OPTION_UNKNOWN", "Choose only from the suggested answers.");
        }
        if (input.asAssumption() && "MANDATORY".equals(q.priority())) {
            throw new Errors.RuleViolation("MANDATORY_CANNOT_BE_ASSUMED", "A mandatory question needs a real answer.");
        }
        if (input.finalAnswer() && !input.asAssumption() && input.answerText().isBlank() && input.selectedOptions().isEmpty()) {
            throw new Errors.BadRequest("ANSWER_EMPTY", "Write an answer or choose a suggested one.");
        }
        if (input.answerText().length() > 20_000) {
            throw new Errors.BadRequest("ANSWER_TOO_LONG", "Answers have at most 20 000 characters.");
        }
        Instant now = clock.instant();
        if (input.finalAnswer()) {
            drafts.contentChanged(q.projectId(), actor);
        }
        store.insertAnswer(new AnswerRow(Ids.newId(), questionId, input.answerText().trim(),
                json.writeValueAsString(input.selectedOptions()), input.asAssumption(), input.finalAnswer(), actor, now));
        if (input.finalAnswer()) {
            String status = input.asAssumption() ? "ASSUMED" : "ANSWERED";
            store.setQuestionStatus(questionId, status, now);
            if (input.asAssumption() && !"ASSUMED".equals(q.status())) {
                String assumed = !input.answerText().isBlank() ? input.answerText().trim()
                        : !input.selectedOptions().isEmpty() ? String.join("; ", input.selectedOptions())
                                : suggested.isEmpty() ? "the most common practice applies" : suggested.getFirst();
                addRegister(actor, q.projectId(), "ASSUMPTION", "Assumption for " + q.questionKey() + " (" + q.text()
                        + "): " + assumed, Map.of("questionKey", q.questionKey()), "ANSWER", questionId);
            }
            audit.record(AuditEvent.byUser(actor, "CLARIFICATION_ANSWERED", q.projectId(),
                    Map.of("questionKey", q.questionKey(), "status", status), AuditEvent.Outcome.SUCCESS));
        }
        return questionnaire(q.projectId()).stream().filter(v -> v.question().id().equals(questionId)).findFirst()
                .orElseThrow();
    }

    // Registers -------------------------------------------------------------------------------------

    public List<RegisterRow> registers(UUID projectId, @Nullable String register) {
        if (register != null && !REGISTERS.contains(register)) {
            throw new Errors.BadRequest("REGISTER_INVALID", "Register is ASSUMPTION, CONSTRAINT, RISK or OPEN_ISSUE.");
        }
        return store.registers(projectId, register);
    }

    @Transactional
    public RegisterRow addRegister(UUID actor, UUID projectId, String register, String text, Map<String, Object> attributes,
            String source, @Nullable UUID questionId) {
        if (!REGISTERS.contains(register)) {
            throw new Errors.BadRequest("REGISTER_INVALID", "Register is ASSUMPTION, CONSTRAINT, RISK or OPEN_ISSUE.");
        }
        if (text.isBlank() || text.length() > 5000) {
            throw new Errors.BadRequest("TEXT_INVALID", "A register entry has 1 to 5 000 characters.");
        }
        drafts.contentChanged(projectId, actor);
        String prefix = REGISTER_PREFIX.get(register);
        String key = prefix + "-" + String.format("%03d", store.nextKey(projectId, prefix));
        RegisterRow row = new RegisterRow(Ids.newId(), projectId, register, key, text.trim(),
                json.writeValueAsString(new LinkedHashMap<>(attributes)), source, questionId, actor, clock.instant());
        store.insertRegister(row);
        return row;
    }
}
