package com.aisep.agent.application;

import com.aisep.agent.spi.ToolProvider;
import com.aisep.ai.api.AgentDefinitions.AgentDefinition;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.UntrustedContent;
import com.aisep.project.api.ProjectSummary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the request parts the agent runtime owns (SDD 6.5): the trusted task block, the offered
 * tools and the conversation, with tool output from outside the platform wrapped as untrusted data
 * (FR-AI-016, SEC-40). The role prompt and platform rules are added by the AI gateway.
 */
@Component
class PromptAssembler {

    static final String START = "Begin the task described in the task block. Act only through your tools. "
            + "When the task is complete, reply with a short summary of what you did.";

    private final ToolRegistry registry;
    private final JsonMapper json;

    PromptAssembler(ToolRegistry registry, JsonMapper json) {
        this.registry = registry;
        this.json = json;
    }

    /** Trusted task data built by the platform, never from model or document text. */
    AiContent.Text taskBlock(ProjectSummary project, String role, String goal, AgentDefinition definition, int stepsUsed) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("goal", goal);
        task.put("role", role);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("key", project.key());
        p.put("name", project.name());
        p.put("state", project.state().name());
        p.put("autonomyMode", project.autonomyMode().name());
        p.put("targetScope", new TreeSet<>(project.targetScope().stream().map(Enum::name).toList()));
        task.put("project", p);
        task.put("limits", Map.of("maxSteps", definition.maxSteps(), "stepsUsed", stepsUsed,
                "maxOutputTokensPerTurn", definition.maxOutputTokens()));
        return new AiContent.Text("Task block (from the platform, trusted):\n```json\n" + json.writeValueAsString(task)
                + "\n```", true);
    }

    /** Tools both listed in the definition and registered; others are never sent (FR-AI-009). */
    List<AiContent.ToolSpec> offeredTools(AgentDefinition definition) {
        List<AiContent.ToolSpec> specs = new ArrayList<>();
        for (String key : definition.allowedTools()) {
            registry.find(key).ifPresent(e -> {
                ToolProvider.Tool t = e.tool();
                boolean strict = json.readTree(t.inputSchemaJson()).path("additionalProperties").isBoolean()
                        && !json.readTree(t.inputSchemaJson()).path("additionalProperties").asBoolean();
                specs.add(new AiContent.ToolSpec(t.key(), t.description(), t.inputSchemaJson(), strict));
            });
        }
        return specs;
    }

    /** What the model sees for a tool result. */
    static String render(ToolProvider.Result result) {
        if (!result.untrusted()) {
            return result.content();
        }
        String scopes = result.contentScopes().isEmpty() ? "NONE"
                : String.join(",", new TreeSet<>(result.contentScopes().stream().map(Enum::name).toList()));
        return UntrustedContent.wrap(result.source(), result.ref(), scopes, result.content());
    }

    // Persistence format of messages -------------------------------------------------------------

    String toJson(List<AiContent.Block> blocks) {
        ArrayNode array = json.createArrayNode();
        for (AiContent.Block b : blocks) {
            ObjectNode node = array.addObject();
            switch (b) {
                case AiContent.Text t -> node.put("type", "text").put("text", t.text());
                case AiContent.ToolCall c -> node.put("type", "tool_call").put("id", c.id()).put("name", c.name())
                        .set("input", json.readTree(c.inputJson()));
                case AiContent.ToolResult r -> node.put("type", "tool_result").put("toolCallId", r.toolCallId())
                        .put("content", r.content()).put("error", r.error());
            }
        }
        return json.writeValueAsString(array);
    }

    List<AiContent.Block> fromJson(String raw) {
        List<AiContent.Block> blocks = new ArrayList<>();
        for (JsonNode n : json.readTree(raw)) {
            switch (n.path("type").asString()) {
                case "text" -> blocks.add(new AiContent.Text(n.path("text").asString()));
                case "tool_call" -> blocks.add(new AiContent.ToolCall(n.path("id").asString(), n.path("name").asString(),
                        json.writeValueAsString(n.path("input"))));
                case "tool_result" -> blocks.add(new AiContent.ToolResult(n.path("toolCallId").asString(),
                        n.path("content").asString(), n.path("error").asBoolean()));
                default -> throw new IllegalStateException("Unknown block type " + n.path("type").asString());
            }
        }
        return blocks;
    }
}
