package com.aisep.ai.application;

import com.aisep.ai.api.AgentDefinitions;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.ai.infrastructure.JdbcAiStore.DefinitionRow;
import com.aisep.ai.infrastructure.JdbcAiStore.ModelRow;
import com.aisep.ai.infrastructure.JdbcAiStore.VersionRow;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Agent definitions with immutable versions; activate and roll back (FR-AI-003, -004). */
@Service
public class AgentDefinitionService implements AgentDefinitions {

    public record NewVersion(String systemPrompt, List<String> allowedTools, @Nullable String modelId, int maxSteps,
            int maxOutputTokens, int turnTimeoutSeconds, String notes) {}

    private final JdbcAiStore store;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;

    AgentDefinitionService(JdbcAiStore store, AuditRecorder audit, JsonMapper json, Clock clock) {
        this.store = store;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    public List<DefinitionRow> definitions() {
        return store.definitions();
    }

    public List<VersionRow> versions(AgentRole role) {
        return store.versions(role.name());
    }

    @Override
    public AgentDefinition active(AgentRole role) {
        DefinitionRow d = store.definition(role.name()).orElseThrow(() -> new Errors.NotFound("The agent definition"));
        return version(role, d.activeVersion()).orElseThrow(() -> new IllegalStateException("Active version missing"));
    }

    @Override
    public Optional<AgentDefinition> version(AgentRole role, int version) {
        return store.version(role.name(), version).map(this::toDefinition);
    }

    private AgentDefinition toDefinition(VersionRow v) {
        List<String> tools = new ArrayList<>();
        json.readTree(v.allowedToolsJson()).forEach(n -> tools.add(n.asString()));
        return new AgentDefinition(AgentRole.valueOf(v.role()), v.versionNo(), v.systemPrompt(), List.copyOf(tools),
                v.modelId(), v.maxSteps(), v.maxOutputTokens(), Duration.ofSeconds(v.turnTimeoutSeconds()));
    }

    @Transactional
    public VersionRow createVersion(UUID actor, AgentRole role, NewVersion body, boolean activate) {
        store.lockDefinition(role.name()).orElseThrow(() -> new Errors.NotFound("The agent definition"));
        if (body.systemPrompt().isBlank()) {
            throw new Errors.BadRequest("PROMPT_REQUIRED", "The system prompt cannot be empty.");
        }
        List<String> tools = List.copyOf(new LinkedHashSet<>(body.allowedTools()));
        List<String> unknown = tools.stream().filter(t -> !AgentTools.CATALOGUE.contains(t)).toList();
        if (!unknown.isEmpty()) {
            throw new Errors.BadRequest("TOOL_UNKNOWN", "Not in the tool catalogue: " + String.join(", ", unknown));
        }
        if (body.modelId() != null) {
            ModelRow model = store.model(body.modelId())
                    .orElseThrow(() -> new Errors.RuleViolation("MODEL_NOT_APPROVED", "The model is not in the approved list."));
            if (!model.active()) {
                throw new Errors.RuleViolation("MODEL_INACTIVE", "The model is deactivated.");
            }
            if (model.maxOutputTokens() != null && body.maxOutputTokens() > model.maxOutputTokens()) {
                throw new Errors.BadRequest("MAX_TOKENS_TOO_HIGH",
                        "The model allows at most " + model.maxOutputTokens() + " output tokens.");
            }
        }
        int no = store.nextVersion(role.name());
        VersionRow row = new VersionRow(Ids.newId(), role.name(), no, body.systemPrompt(), json.writeValueAsString(tools),
                body.modelId(), body.maxSteps(), body.maxOutputTokens(), body.turnTimeoutSeconds(), body.notes(), actor,
                clock.instant());
        store.insertVersion(row);
        Map<String, Object> target = new HashMap<>();
        target.put("role", role.name());
        target.put("version", no);
        target.put("modelId", body.modelId() == null ? "" : body.modelId());
        audit.record(AuditEvent.byUser(actor, "AGENT_DEFINITION_VERSION_CREATED", null, target, AuditEvent.Outcome.SUCCESS));
        if (activate) {
            activate(actor, role, no);
        }
        return row;
    }

    @Transactional
    public DefinitionRow activate(UUID actor, AgentRole role, int version) {
        DefinitionRow d = store.lockDefinition(role.name()).orElseThrow(() -> new Errors.NotFound("The agent definition"));
        VersionRow v = store.version(role.name(), version).orElseThrow(() -> new Errors.NotFound("The version"));
        if (v.modelId() != null) {
            ModelRow model = store.model(v.modelId()).orElseThrow();
            if (!model.active()) {
                throw new Errors.RuleViolation("MODEL_INACTIVE", "This version uses a deactivated model.");
            }
        }
        store.setActiveVersion(role.name(), version, actor, clock.instant());
        audit.record(AuditEvent.byUser(actor, "AGENT_DEFINITION_ACTIVATED", null,
                Map.of("role", role.name(), "version", version, "previous", d.activeVersion()), AuditEvent.Outcome.SUCCESS));
        return store.definition(role.name()).orElseThrow();
    }

    /** Activates the newest version older than the active one. */
    @Transactional
    public DefinitionRow rollback(UUID actor, AgentRole role) {
        DefinitionRow d = store.lockDefinition(role.name()).orElseThrow(() -> new Errors.NotFound("The agent definition"));
        int target = store.versions(role.name()).stream().mapToInt(VersionRow::versionNo)
                .filter(n -> n < d.activeVersion()).max()
                .orElseThrow(() -> new Errors.RuleViolation("NO_EARLIER_VERSION", "There is no earlier version."));
        return activate(actor, role, target);
    }
}
