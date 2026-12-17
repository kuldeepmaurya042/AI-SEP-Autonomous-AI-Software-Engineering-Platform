package com.aisep.requirements.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.intake.api.DocumentFragments;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import com.aisep.requirements.infrastructure.JdbcRequirementStore.Current;
import com.aisep.shared.AisepException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Requirements Analyst's tools (SDD 6.4). Reading tools return project content as untrusted
 * data in the REQ_DOCS scope; submit tools validate the payload and write through the module's
 * services, so the model's output never becomes data without these checks (ADR-13, FR-AI-017).
 */
@Component
class RequirementTools implements ToolProvider {

    private static final Set<ContentScope> REQ = Set.of(ContentScope.REQ_DOCS);
    private static final int PAGE = 40;

    private final JdbcRequirementStore store;
    private final DocumentFragments documents;
    private final RequirementService requirements;
    private final ClarificationService clarification;
    private final BaselineService baselines;
    private final JsonMapper json;

    RequirementTools(JdbcRequirementStore store, DocumentFragments documents, RequirementService requirements,
            ClarificationService clarification, BaselineService baselines, JsonMapper json) {
        this.store = store;
        this.documents = documents;
        this.requirements = requirements;
        this.clarification = clarification;
        this.baselines = baselines;
        this.json = json;
    }

    private static final String READ_SCHEMA = """
            {"type":"object","properties":{
              "part":{"type":"string","enum":["documents","requirements","questions"],
                      "description":"documents: extracted text of the project's documents; requirements: recorded requirements; questions: clarification questions with answers"},
              "offset":{"type":"integer","minimum":0,"description":"Index of the first item (paging)"}},
             "required":["part"]}""";

    private static final String SOURCE = """
            {"type":"object","description":"A document source {documentId, version, location} or an answer {questionKey}",
             "properties":{"documentId":{"type":"string"},"version":{"type":"integer"},"location":{"type":"string"},
                           "questionKey":{"type":"string"}}}""";

    private static final String EXTRACT_SCHEMA = """
            {"type":"object","properties":{"requirements":{"type":"array","items":{"type":"object","properties":{
              "type":{"type":"string","enum":["FUNCTIONAL","NON_FUNCTIONAL","CONSTRAINT","INTERFACE","DATA"]},
              "text":{"type":"string"},"priority":{"type":"string","enum":["MUST","SHOULD","COULD","WONT"]},
              "acceptanceCriteria":{"type":"string"},"rationale":{"type":"string"},
              "sourceRefs":{"type":"array","items":%s}},
              "required":["type","text","priority","sourceRefs"]}}},"required":["requirements"]}""".formatted(SOURCE);

    private static final String QUESTION = """
            {"type":"object","properties":{
              "relatedRequirementKeys":{"type":"array","items":{"type":"string"}},
              "category":{"type":"string","enum":["MISSING","AMBIGUOUS","CONTRADICTORY","TECHNOLOGY","INFRASTRUCTURE","DATABASE","SECURITY","INTEGRATION","PERFORMANCE","ACCEPTANCE_CRITERIA","OPERATIONAL","BACKUP_RECOVERY"]},
              "lens":{"type":"string","enum":["ARCHITECTURE","TESTABILITY","SECURITY","OPERATIONS"]},
              "text":{"type":"string"},"reason":{"type":"string"},"impact":{"type":"string","description":"Impact if unresolved"},
              "priority":{"type":"string","enum":["MANDATORY","OPTIONAL"]},
              "suggestedAnswers":{"type":"array","items":{"type":"string"}},
              "parentQuestionKey":{"type":"string"}},
             "required":["category","text","reason","impact","priority"]}""";

    private static final String QUESTIONNAIRE_SCHEMA = """
            {"type":"object","properties":{
              "coverage":{"type":"array","description":"One entry for each of the 12 gap categories and each of the 4 lenses",
                "items":{"type":"object","properties":{"item":{"type":"string"},
                  "status":{"type":"string","enum":["COVERED","NOT_APPLICABLE"]},"note":{"type":"string"}},
                  "required":["item","status"]}},
              "questions":{"type":"array","items":%s}},"required":["coverage","questions"]}""".formatted(QUESTION);

    private static final String FOLLOWUP_SCHEMA = """
            {"type":"object","properties":{"followUps":{"type":"array","items":%s}},"required":["followUps"]}"""
            .formatted(QUESTION);

    private static final String REGISTER_SCHEMA = """
            {"type":"object","properties":{"entries":{"type":"array","items":{"type":"object","properties":{
              "register":{"type":"string","enum":["ASSUMPTION","CONSTRAINT","RISK","OPEN_ISSUE"]},
              "text":{"type":"string"},
              "attributes":{"type":"object","description":"For risks: likelihood, impact, mitigation"}},
              "required":["register","text"]}}},"required":["entries"]}""";

    private static final String BASELINE_SCHEMA = """
            {"type":"object","properties":{"summary":{"type":"string"}},"required":["summary"]}""";

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("read_requirements", "Reads the project's requirement material in pages of " + PAGE
                        + " items: extracted document text with source references, recorded requirements, or "
                        + "clarification questions with their answers.", READ_SCHEMA, Operation.REQUIREMENT_READ, REQ),
                new Tool("read_baseline", "Reads the approved requirement baseline.", "{\"type\":\"object\",\"properties\":{}}",
                        Operation.REQUIREMENT_READ, REQ),
                new Tool("submit_extracted_requirements", "Records candidate requirements, each linked to its source.",
                        EXTRACT_SCHEMA, Operation.ANALYST_RUN, Set.of()),
                new Tool("submit_questionnaire", "Submits the one consolidated clarification questionnaire of this round.",
                        QUESTIONNAIRE_SCHEMA, Operation.ANALYST_RUN, Set.of()),
                new Tool("submit_followups", "Submits follow-up questions to answers that created new ambiguity.",
                        FOLLOWUP_SCHEMA, Operation.ANALYST_RUN, Set.of()),
                new Tool("submit_registers", "Records assumptions, constraints, risks and open issues.", REGISTER_SCHEMA,
                        Operation.ANALYST_RUN, Set.of()),
                new Tool("submit_baseline_draft", "Creates the baseline draft for approval when no mandatory question is open.",
                        BASELINE_SCHEMA, Operation.ANALYST_RUN, Set.of()));
    }

    @Override
    public Result execute(Invocation inv) {
        JsonNode in = json.readTree(inv.inputJson());
        try {
            return switch (inv.toolKey()) {
                case "read_requirements" -> read(inv.projectId(), in.path("part").asString(""), Math.max(0, in.path("offset").asInt(0)));
                case "read_baseline" -> readBaseline(inv.projectId());
                case "submit_extracted_requirements" -> extract(inv, in);
                case "submit_questionnaire" -> questionnaire(inv, in);
                case "submit_followups" -> followUps(inv, in);
                case "submit_registers" -> registers(inv, in);
                case "submit_baseline_draft" -> {
                    var b = baselines.createDraft(inv.userId(), inv.projectId(), in.path("summary").asString(""));
                    yield Result.platform("Baseline " + b.baselineNo() + " drafted (" + b.status() + ").");
                }
                default -> Result.error("Unknown tool.");
            };
        } catch (AisepException e) {
            return Result.error("Not saved: " + e.getMessage());
        }
    }

    private Result page(String what, List<?> items, int offset) {
        int end = Math.min(items.size(), offset + PAGE);
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("part", what);
        page.put("total", items.size());
        page.put("offset", offset);
        page.put("items", offset >= items.size() ? List.of() : items.subList(offset, end));
        page.put("nextOffset", end < items.size() ? end : null);
        return Result.data(json.writeValueAsString(page), "requirements-module", what + " from " + offset, REQ);
    }

    private Result read(UUID projectId, String part, int offset) {
        switch (part) {
            case "documents" -> {
                List<Map<String, Object>> items = new ArrayList<>();
                for (DocumentFragments.Fragment f : documents.currentFragments(projectId)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("documentId", f.documentId().toString());
                    m.put("document", f.documentName());
                    m.put("version", f.version());
                    m.put("location", f.sourceRef());
                    m.put("kind", f.kind());
                    if (f.ocrConfidence() != null) {
                        m.put("ocrConfidence", f.ocrConfidence());
                        m.put("lowConfidence", f.lowConfidence());
                    }
                    m.put("text", f.content());
                    items.add(m);
                }
                return page("documents", items, offset);
            }
            case "requirements" -> {
                List<Map<String, Object>> items = new ArrayList<>();
                for (Current c : requirements.list(projectId)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("key", c.requirement().reqKey());
                    m.put("type", c.requirement().type());
                    m.put("status", c.requirement().status());
                    m.put("priority", c.version().priority());
                    m.put("text", c.version().text());
                    m.put("acceptanceCriteria", c.version().acceptanceCriteria());
                    items.add(m);
                }
                return page("requirements", items, offset);
            }
            case "questions" -> {
                List<Map<String, Object>> items = new ArrayList<>();
                for (ClarificationService.QuestionView v : clarification.questionnaire(projectId)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("key", v.question().questionKey());
                    m.put("status", v.question().status());
                    m.put("priority", v.question().priority());
                    m.put("category", v.question().category());
                    m.put("text", v.question().text());
                    if (v.parentKey() != null) {
                        m.put("parent", v.parentKey());
                    }
                    if (v.duplicateOfKey() != null) {
                        m.put("duplicateOf", v.duplicateOfKey());
                    }
                    if (v.answer() != null && v.answer().finalAnswer()) {
                        m.put("answer", v.answer().answerText());
                        m.put("selectedOptions", json.readTree(v.answer().selectedOptionsJson()));
                        m.put("acceptedAsAssumption", v.answer().asAssumption());
                    }
                    items.add(m);
                }
                return page("questions", items, offset);
            }
            default -> {
                return Result.error("part is documents, requirements or questions.");
            }
        }
    }

    private Result readBaseline(UUID projectId) {
        var approved = baselines.approved(projectId);
        if (approved.isEmpty()) {
            return Result.platform("There is no approved baseline yet.");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (JdbcRequirementStore.BaselineEntry e : store.baselineEntries(approved.get().id())) {
            items.add(Map.of("key", e.reqKey(), "type", e.version().type(), "priority", e.version().priority(), "text",
                    e.version().text(), "acceptanceCriteria", e.version().acceptanceCriteria()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("baseline", approved.get().baselineNo());
        out.put("requirements", items);
        out.put("registers", json.readTree(approved.get().registersJson()));
        return Result.data(json.writeValueAsString(out), "requirements-module", "baseline " + approved.get().baselineNo(), REQ);
    }

    private static List<String> strings(JsonNode n) {
        List<String> list = new ArrayList<>();
        if (n.isArray()) {
            n.forEach(x -> list.add(x.asString()));
        }
        return list;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isString() ? v.asString() : "";
    }

    private Result extract(Invocation inv, JsonNode in) {
        List<String> keys = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int i = 0;
        for (JsonNode r : in.path("requirements")) {
            i++;
            try {
                Current c = requirements.create(inv.userId(), inv.projectId(), new RequirementService.NewRequirement(
                        text(r, "type"), text(r, "text"), text(r, "priority"), text(r, "acceptanceCriteria"),
                        requirements.refs(r.path("sourceRefs")), text(r, "rationale")), inv.sessionId(), "PROPOSED", true);
                keys.add(c.requirement().reqKey());
            } catch (AisepException e) {
                errors.add("item " + i + ": " + e.getMessage());
            }
        }
        if (keys.isEmpty() && errors.isEmpty()) {
            return Result.error("No requirements were given.");
        }
        return new Result("Saved " + keys.size() + " requirement(s): " + String.join(", ", keys)
                + (errors.isEmpty() ? "." : ". Not saved: " + String.join("; ", errors)), !errors.isEmpty(), false,
                "platform", "", Set.of(), null);
    }

    private List<ClarificationService.NewQuestion> questions(JsonNode list) {
        List<ClarificationService.NewQuestion> questions = new ArrayList<>();
        for (JsonNode q : list) {
            questions.add(new ClarificationService.NewQuestion(strings(q.path("relatedRequirementKeys")), text(q, "category"),
                    q.path("lens").isString() ? q.path("lens").asString() : null, text(q, "text"), text(q, "reason"),
                    text(q, "impact"), text(q, "priority"), strings(q.path("suggestedAnswers")),
                    q.path("parentQuestionKey").isString() ? q.path("parentQuestionKey").asString() : null));
        }
        return questions;
    }

    private Result questionnaire(Invocation inv, JsonNode in) {
        List<ClarificationService.Coverage> coverage = new ArrayList<>();
        for (JsonNode c : in.path("coverage")) {
            coverage.add(new ClarificationService.Coverage(text(c, "item"), text(c, "status"), text(c, "note")));
        }
        ClarificationService.Submitted s = clarification.submitQuestionnaire(inv.userId(), inv.projectId(), inv.sessionId(),
                coverage, questions(in.path("questions")));
        return Result.platform("Questionnaire saved: " + s.created() + " question(s), " + s.duplicates()
                + " linked as duplicates of existing questions: " + String.join(", ", s.keys()) + ".");
    }

    private Result followUps(Invocation inv, JsonNode in) {
        ClarificationService.Submitted s = clarification.submitFollowUps(inv.userId(), inv.projectId(), inv.sessionId(),
                questions(in.path("followUps")));
        return Result.platform("Follow-ups saved: " + s.created() + " question(s), " + s.duplicates()
                + " duplicates: " + String.join(", ", s.keys()) + ".");
    }

    private Result registers(Invocation inv, JsonNode in) {
        List<String> keys = new ArrayList<>();
        for (JsonNode e : in.path("entries")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> attributes = e.path("attributes").isObject() ? json.convertValue(e.path("attributes"), Map.class)
                    : Map.of();
            keys.add(clarification.addRegister(inv.userId(), inv.projectId(), text(e, "register"), text(e, "text"), attributes,
                    "ANALYST", null).entryKey());
        }
        return Result.platform("Saved register entries: " + String.join(", ", keys) + ".");
    }
}
