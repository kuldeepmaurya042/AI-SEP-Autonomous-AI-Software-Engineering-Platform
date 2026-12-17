package com.aisep.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds Messages API event streams in the documented format and serves them in order from WireMock,
 * so agent tests can script what the "model" does turn by turn.
 */
public final class AnthropicSimulator {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final WireMockServer server;
    private final String model;

    public AnthropicSimulator(WireMockServer server, String model) {
        this.server = server;
        this.model = model;
    }

    private static String event(String name, Map<String, Object> data) {
        return "event: " + name + "\ndata: " + JSON.writeValueAsString(data) + "\n\n";
    }

    private String start() {
        return event("message_start", Map.of("type", "message_start", "message", Map.of("id", "msg_x", "type", "message",
                "role", "assistant", "model", model, "content", List.of(), "usage", Map.of("input_tokens", 100,
                        "output_tokens", 1))));
    }

    private static String end(String stopReason) {
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("stop_reason", stopReason);
        delta.put("stop_sequence", null);
        return event("message_delta", Map.of("type", "message_delta", "delta", delta, "usage", Map.of("output_tokens", 20)))
                + event("message_stop", Map.of("type", "message_stop"));
    }

    private static String text(int index, String text) {
        return event("content_block_start", Map.of("type", "content_block_start", "index", index, "content_block",
                Map.of("type", "text", "text", "")))
                + event("content_block_delta", Map.of("type", "content_block_delta", "index", index, "delta",
                        Map.of("type", "text_delta", "text", text)))
                + event("content_block_stop", Map.of("type", "content_block_stop", "index", index));
    }

    private static String tool(int index, String id, String name, String inputJson) {
        return event("content_block_start", Map.of("type", "content_block_start", "index", index, "content_block",
                Map.of("type", "tool_use", "id", id, "name", name, "input", Map.of())))
                + event("content_block_delta", Map.of("type", "content_block_delta", "index", index, "delta",
                        Map.of("type", "input_json_delta", "partial_json", inputJson)))
                + event("content_block_stop", Map.of("type", "content_block_stop", "index", index));
    }

    /** A turn that calls tools: id, name, input JSON triples. */
    public String toolTurn(String... idNameInput) {
        StringBuilder sb = new StringBuilder(start()).append(text(0, "Working on it."));
        for (int i = 0; i < idNameInput.length; i += 3) {
            sb.append(tool(1 + i / 3, idNameInput[i], idNameInput[i + 1], idNameInput[i + 2]));
        }
        return sb.append(end("tool_use")).toString();
    }

    /** A tool turn with input given as an object, serialised for the stream. */
    public String toolTurn(String id, String name, Object input) {
        return toolTurn(new String[] {id, name, input instanceof String str ? str : JSON.writeValueAsString(input)});
    }

    /** Serialises a tool input for the multi-call {@link #toolTurn(String...)}. */
    public static String json(Object input) {
        return JSON.writeValueAsString(input);
    }

    public String finalTurn(String text) {
        return start() + text(0, text) + end("end_turn");
    }

    /** Serves the streams in order for successive Messages API calls. */
    public void script(String... streams) {
        server.resetAll();
        String scenario = "s-" + UUID.randomUUID();
        for (int i = 0; i < streams.length; i++) {
            server.stubFor(post(urlEqualTo("/v1/messages")).inScenario(scenario)
                    .whenScenarioStateIs(i == 0 ? STARTED : "step" + i)
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "text/event-stream").withBody(streams[i]))
                    .willSetStateTo("step" + (i + 1)));
        }
    }

    /**
     * Adds a second script, without resetting the first, for requests whose body contains {@code
     * marker} (e.g. a task key in the session's goal). It takes priority, so sessions that run at the
     * same time each get their own turns.
     */
    public void alsoScript(String marker, String... streams) {
        String scenario = "m-" + UUID.randomUUID();
        for (int i = 0; i < streams.length; i++) {
            server.stubFor(post(urlEqualTo("/v1/messages")).atPriority(1).withRequestBody(containing(marker)).inScenario(scenario)
                    .whenScenarioStateIs(i == 0 ? STARTED : "step" + i)
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "text/event-stream").withBody(streams[i]))
                    .willSetStateTo("step" + (i + 1)));
        }
    }

    /** Answers every Messages API call with {@code stream}, for tests where many sessions run at once. */
    public void always(String stream) {
        server.resetAll();
        server.stubFor(post(urlEqualTo("/v1/messages"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "text/event-stream").withBody(stream)));
    }

    /** Request bodies sent to the Messages API, oldest first. */
    public List<JsonNode> sentBodies() {
        List<JsonNode> bodies = new ArrayList<>();
        for (LoggedRequest r : server.findAll(postRequestedFor(urlEqualTo("/v1/messages")))) {
            bodies.add(JSON.readTree(r.getBodyAsString()));
        }
        return bodies;
    }
}
