package com.aisep.ai.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.ai.api.AIProvider;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.AiEvent;
import com.aisep.ai.api.AiProviderException;
import com.aisep.ai.api.AiRequest;
import com.aisep.ai.api.AiStopReason;
import com.aisep.ai.api.AiTurnResult;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Contract tests of the Claude adapter against recorded Messages API streams and error responses
 * served by WireMock (FR-AI-019, SDD 6.8). They pin the request the adapter sends (endpoint,
 * headers, fields) and how each documented response is mapped.
 */
@Tag("FR-AI-019")
class ClaudeAIProviderContractTest {

    private static final String KEY = "sk-ant-test-0000000000000000";
    private static WireMockServer server;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ClaudeAIProvider provider;
    private OrgRateLimiter limiter;

    @BeforeAll
    static void start() {
        server = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void setUp() {
        server.resetAll();
        AiProperties props = new AiProperties(KEY, "http://127.0.0.1:" + server.port(), Duration.ofSeconds(30), 0,
                Duration.ofMillis(10), Duration.ofMillis(50), 1000, 1_000_000, Duration.ofMinutes(5), 3);
        limiter = new OrgRateLimiter(props, Clock.systemUTC());
        provider = new ClaudeAIProvider(props, limiter, JSON);
    }

    private static String fixture(String name) {
        try (InputStream in = ClaudeAIProviderContractTest.class.getResourceAsStream("/ai/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void stream(String fixture) {
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "text/event-stream").withHeader("request-id", "req_test_1")
                .withHeader("anthropic-ratelimit-requests-remaining", "49").withBody(fixture(fixture))));
    }

    private static AiRequest request(Duration timeout) {
        return new AiRequest("test-model-1",
                List.of(new AiContent.Text("You are a test."), new AiContent.Text("Rules.", true)),
                List.of(AiContent.Message.user("Hello"),
                        new AiContent.Message(AiContent.Role.ASSISTANT, List.of(
                                new AiContent.ToolCall("toolu_00", "list_files", "{\"dir\":\"src\"}"))),
                        new AiContent.Message(AiContent.Role.USER, List.of(
                                new AiContent.ToolResult("toolu_00", "Main.java", false)))),
                List.of(new AiContent.ToolSpec("read_file", "Reads a file",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"],"
                                + "\"additionalProperties\":false}", true)),
                1024, timeout, "corr-1");
    }

    private JsonNode sentBody() {
        List<LoggedRequest> requests = server.findAll(postRequestedFor(urlEqualTo("/v1/messages")));
        assertThat(requests).hasSize(1);
        return JSON.readTree(requests.getFirst().getBodyAsString());
    }

    @Test
    @Tag("FR-AI-002") @Tag("FR-AI-014") @Tag("FR-AI-008")
    void streamsTextAndReportsUsageFromTheResponse() {
        stream("text-stream.sse");
        List<AiEvent> events = new ArrayList<>();
        AiTurnResult result = provider.converse(request(Duration.ofSeconds(30)), events::add, () -> false);

        assertThat(result.text()).isEqualTo("Hello there");
        assertThat(result.stopReason()).isEqualTo(AiStopReason.END_TURN);
        assertThat(result.usage().inputTokens()).isEqualTo(25);
        assertThat(result.usage().outputTokens()).as("message_delta usage is cumulative").isEqualTo(15);
        assertThat(result.usage().cacheWriteTokens()).isEqualTo(10);
        assertThat(result.usage().cacheReadTokens()).isEqualTo(5);
        assertThat(result.providerRequestId()).isEqualTo("req_test_1");
        assertThat(events).filteredOn(AiEvent.TextDelta.class::isInstance).hasSize(2);
        assertThat(events.getLast()).isEqualTo(new AiEvent.Stopped(AiStopReason.END_TURN));

        server.verify(postRequestedFor(urlEqualTo("/v1/messages"))
                .withHeader("Authorization", equalTo("Bearer " + KEY))
                .withHeader("anthropic-version", equalTo("2026-10-21"))
                .withHeader("content-type", com.github.tomakehurst.wiremock.client.WireMock.containing("application/json")));
        JsonNode body = sentBody();
        assertThat(body.get("model").asString()).isEqualTo("test-model-1");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(1024);
        assertThat(body.get("stream").asBoolean()).isTrue();
        assertThat(body.get("system").get(1).get("cache_control").get("type").asString()).isEqualTo("ephemeral");
        assertThat(body.get("system").get(0).has("cache_control")).isFalse();
        JsonNode messages = body.get("messages");
        assertThat(messages.get(0).get("role").asString()).isEqualTo("user");
        assertThat(messages.get(1).get("content").get(0).get("type").asString()).isEqualTo("tool_use");
        assertThat(messages.get(1).get("content").get(0).get("input").get("dir").asString()).isEqualTo("src");
        assertThat(messages.get(2).get("content").get(0).get("type").asString()).isEqualTo("tool_result");
        assertThat(messages.get(2).get("content").get(0).get("tool_use_id").asString()).isEqualTo("toolu_00");
        JsonNode tool = body.get("tools").get(0);
        assertThat(tool.get("name").asString()).isEqualTo("read_file");
        assertThat(tool.get("strict").asBoolean()).isTrue();
        assertThat(tool.get("input_schema").get("type").asString()).isEqualTo("object");
        assertThat(tool.get("input_schema").get("required").get(0).asString()).isEqualTo("path");
        assertThat(tool.get("input_schema").get("additionalProperties").asBoolean()).isFalse();
        assertThat(tool.get("cache_control").get("type").asString()).isEqualTo("ephemeral");
    }

    @Test
    @Tag("FR-AI-010")
    void assemblesToolCallsFromPartialJson() {
        stream("tool-stream.sse");
        List<AiEvent> events = new ArrayList<>();
        AiTurnResult result = provider.converse(request(Duration.ofSeconds(30)), events::add, () -> false);

        assertThat(result.stopReason()).isEqualTo(AiStopReason.TOOL_USE);
        assertThat(result.text()).isEqualTo("Let me read it.");
        assertThat(result.toolCalls()).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("toolu_01");
            assertThat(c.name()).isEqualTo("read_file");
            assertThat(JSON.readTree(c.inputJson()).get("path").asString()).isEqualTo("src/Main.java");
        });
        assertThat(events).anyMatch(e -> e instanceof AiEvent.ToolCallReceived t && t.call().id().equals("toolu_01"));
        assertThat(result.usage().inputTokens()).isEqualTo(472);
        assertThat(result.usage().outputTokens()).isEqualTo(89);
    }

    @Test
    void reportsRefusalsAsAStopReason() {
        stream("refusal-stream.sse");
        AiTurnResult result = provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false);
        assertThat(result.stopReason()).isEqualTo(AiStopReason.REFUSAL);
        assertThat(result.content()).isEmpty();
    }

    @Test
    @Tag("FR-AI-011") @Tag("FR-AI-012")
    void rateLimitIsRetryableWithTheProvidersRetryAfter() {
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(429)
                .withHeader("Content-Type", "application/json").withHeader("retry-after", "7")
                .withBody("{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"Number of requests "
                        + "has exceeded your rate limit\"},\"request_id\":\"req_x\"}")));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.code()).isEqualTo("RATE_LIMITED");
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.retryAfter()).isEqualTo(Duration.ofSeconds(7));
                });
        AtomicInteger checks = new AtomicInteger();
        assertThat(limiter.acquire(() -> checks.incrementAndGet() > 2)).as("the limiter pauses all callers").isFalse();
    }

    @Test
    @Tag("FR-AI-011")
    void overloadAndServerErrorsAreRetryable() {
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(529)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}")));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.code()).isEqualTo("OVERLOADED");
                });
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(500)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"Internal\"}}")));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.code()).isEqualTo("PROVIDER_ERROR");
                });
    }

    @Test
    @Tag("FR-AI-011")
    void clientErrorsAreNotRetryable() {
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad\"}}")));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isFalse();
                    assertThat(e.code()).isEqualTo("INVALID_REQUEST");
                });
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(401)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}")));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isFalse();
                    assertThat(e.code()).isEqualTo("AUTHENTICATION_FAILED");
                    assertThat(e.getMessage()).doesNotContain(KEY);
                });
    }

    @Test
    @Tag("FR-AI-011") @Tag("FR-AI-014")
    void anErrorEventMidStreamIsRetryableAndKeepsTheUsageSeen() {
        stream("overloaded-midstream.sse");
        List<AiEvent> events = new ArrayList<>();
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), events::add, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.code()).isEqualTo("OVERLOADED");
                    assertThat(e.partialUsage()).isNotNull();
                    assertThat(e.partialUsage().inputTokens()).isEqualTo(30);
                });
        assertThat(events).contains(new AiEvent.TextDelta("Partial"));
    }

    @Test
    @Tag("FR-AI-011")
    void aStreamThatEndsWithoutAStopReasonIsRetryable() {
        stream("truncated-stream.sse");
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.code()).isEqualTo("STREAM_INCOMPLETE");
                });
    }

    @Test
    void aMalformedStreamIsReported() {
        stream("malformed-stream.sse");
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(30)), e -> {}, () -> false))
                .isInstanceOf(AiProviderException.class);
    }

    @Test
    @Tag("FR-AI-011")
    void timeoutsAndDroppedConnectionsAreRetryable() {
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "text/event-stream").withFixedDelay(3000).withBody(fixture("text-stream.sse"))));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(1)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> {
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.code()).isEqualTo("PROVIDER_UNREACHABLE");
                });
        server.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertThatThrownBy(() -> provider.converse(request(Duration.ofSeconds(5)), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> assertThat(e.retryable()).isTrue());
    }

    @Test
    @Tag("FR-AI-013")
    void cancellationStopsReadingTheStream() {
        stream("text-stream.sse");
        AtomicInteger polls = new AtomicInteger();
        List<AiEvent> events = new ArrayList<>();
        AiTurnResult result = provider.converse(request(Duration.ofSeconds(30)), events::add,
                () -> polls.incrementAndGet() > 2);
        assertThat(result.stopReason()).isEqualTo(AiStopReason.CANCELLED);
        assertThat(events.getLast()).isEqualTo(new AiEvent.Stopped(AiStopReason.CANCELLED));
    }

    @Test
    @Tag("FR-AI-006")
    void validatesModelsWithTheModelsApi() {
        server.stubFor(get(urlEqualTo("/v1/models/test-model-1")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"test-model-1\",\"created_at\":\"2026-07-24T00:00:00Z\",\"display_name\":\"Test Model 1\","
                        + "\"max_input_tokens\":200000,\"max_tokens\":64000,\"type\":\"model\"}")));
        server.stubFor(get(urlEqualTo("/v1/models/nope")).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"type\":\"error\",\"error\":{\"type\":\"not_found_error\",\"message\":\"model: nope\"}}")));
        AIProvider.ModelCheck ok = provider.validateModel("test-model-1");
        assertThat(ok.valid()).isTrue();
        assertThat(ok.displayName()).isEqualTo("Test Model 1");
        assertThat(ok.contextWindow()).isEqualTo(200000L);
        assertThat(ok.maxOutputTokens()).isEqualTo(64000L);
        assertThat(provider.validateModel("nope").valid()).isFalse();
    }

    @Test
    @Tag("FR-AI-015")
    void theKeyGoesOnlyToAnHttpsHostOrALoopbackTestServer() {
        ClaudeAIProvider.checkBaseUrl("https://api.anthropic.com");
        ClaudeAIProvider.checkBaseUrl("http://127.0.0.1:8089");
        assertThatThrownBy(() -> ClaudeAIProvider.checkBaseUrl("http://api.example.com"))
                .isInstanceOf(IllegalStateException.class);
    }
}
