package com.aisep.ai.infrastructure;

import com.aisep.ai.api.AIProvider;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.AiEvent;
import com.aisep.ai.api.AiEventListener;
import com.aisep.ai.api.AiProviderException;
import com.aisep.ai.api.AiRequest;
import com.aisep.ai.api.AiStopReason;
import com.aisep.ai.api.AiTurnResult;
import com.aisep.ai.api.AiUsage;
import com.aisep.platform.spi.ConnectionCheck;
import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.RequestOptions;
import com.anthropic.core.http.Headers;
import com.anthropic.core.http.HttpResponseFor;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.NotFoundException;
import com.anthropic.errors.SseException;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.RawContentBlockDelta;
import com.anthropic.models.messages.RawContentBlockStartEvent;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlockParam;
import com.anthropic.models.messages.Usage;
import com.anthropic.models.models.ModelInfo;
import com.anthropic.models.models.ModelListParams;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Claude on the direct Anthropic Messages API through the official Java SDK (FR-AI-002, ADR-05).
 * Streaming over server-sent events; the SDK's own retries are off because the gateway retries with
 * backoff and the organisation-wide limiter (FR-AI-011, -012). Request fields follow the API
 * reference: {@code model}, {@code system}, {@code messages}, {@code tools}, {@code max_tokens},
 * {@code stream}. SDK 3.x sends API version {@code 2026-10-21} ({@code anthropic-version}) and the key
 * as {@code Authorization: Bearer}; no sampling parameters are sent, which that version rejects.
 */
@Component
public class ClaudeAIProvider implements AIProvider, ConnectionCheck {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAIProvider.class);
    private static final CacheControlEphemeral CACHE = CacheControlEphemeral.builder().build();

    private final AiProperties properties;
    private final OrgRateLimiter limiter;
    private final JsonMapper json;
    private volatile @Nullable AnthropicClient client;

    public ClaudeAIProvider(AiProperties properties, OrgRateLimiter limiter, JsonMapper json) {
        this.properties = properties;
        this.limiter = limiter;
        this.json = json;
        checkBaseUrl(properties.baseUrl());
    }

    /** The key goes only to the provider host over HTTPS; plain HTTP is allowed for loopback test servers only. */
    static void checkBaseUrl(String baseUrl) {
        URI uri = URI.create(baseUrl);
        String host = uri.getHost() == null ? "" : uri.getHost();
        boolean loopback = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1");
        if (!"https".equals(uri.getScheme()) && !(loopback && "http".equals(uri.getScheme()))) {
            throw new IllegalStateException("aisep.ai.base-url must use https (http only for a loopback test server)");
        }
    }

    @Override
    public String name() {
        return "anthropic";
    }

    @Override
    public boolean configured() {
        return properties.keyConfigured();
    }

    @Override
    public ProviderCapabilities capabilities() {
        return new ProviderCapabilities(true, true, true);
    }

    private AnthropicClient client() {
        AnthropicClient c = client;
        if (c == null) {
            synchronized (this) {
                c = client;
                if (c == null) {
                    if (!configured()) {
                        throw new AiProviderException("AI_NOT_CONFIGURED", "No Anthropic API key is configured.", false,
                                null, 0, null, null);
                    }
                    c = AnthropicOkHttpClient.builder()
                            .apiKey(properties.anthropicApiKey())
                            .baseUrl(properties.baseUrl())
                            .maxRetries(0)
                            .timeout(properties.requestTimeout())
                            .build();
                    client = c;
                }
            }
        }
        return c;
    }

    // Request mapping -----------------------------------------------------------------------------

    MessageCreateParams params(AiRequest request) {
        MessageCreateParams.Builder b = MessageCreateParams.builder()
                .model(request.modelId())
                .maxTokens(request.maxOutputTokens());
        if (!request.system().isEmpty()) {
            List<TextBlockParam> system = new ArrayList<>();
            for (AiContent.Text t : request.system()) {
                system.add(textBlock(t));
            }
            b.system(MessageCreateParams.System.ofTextBlockParams(system));
        }
        for (AiContent.Message m : request.messages()) {
            List<ContentBlockParam> blocks = new ArrayList<>();
            for (AiContent.Block block : m.blocks()) {
                blocks.add(switch (block) {
                    case AiContent.Text t -> ContentBlockParam.ofText(textBlock(t));
                    case AiContent.ToolCall c -> ContentBlockParam.ofToolUse(ToolUseBlockParam.builder().id(c.id())
                            .name(c.name()).input(ToolUseBlockParam.Input.builder()
                                    .putAllAdditionalProperties(jsonObject(c.inputJson())).build())
                            .build());
                    case AiContent.ToolResult r -> ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(r.toolCallId()).content(r.content()).isError(r.error()).build());
                });
            }
            b.addMessage(m.role() == AiContent.Role.USER ? MessageParam.ofUserOfContentBlockParams(blocks)
                    : MessageParam.ofAssistantOfContentBlockParams(blocks));
        }
        List<AiContent.ToolSpec> tools = request.tools();
        for (int i = 0; i < tools.size(); i++) {
            b.addTool(tool(tools.get(i), i == tools.size() - 1));
        }
        return b.build();
    }

    private static TextBlockParam textBlock(AiContent.Text t) {
        TextBlockParam.Builder tb = TextBlockParam.builder().text(t.text());
        if (t.cacheBreakpoint()) {
            tb.cacheControl(CACHE);
        }
        return tb.build();
    }

    /** The last tool carries the cache marker so the stable tool list is cached with the system prompt. */
    private Tool tool(AiContent.ToolSpec spec, boolean last) {
        Map<String, JsonValue> schema = jsonObject(spec.inputSchemaJson());
        Tool.InputSchema.Builder sb = Tool.InputSchema.builder().type(JsonValue.from("object"));
        schema.forEach((k, v) -> {
            switch (k) {
                case "type" -> { }
                case "properties" -> sb.properties(Tool.InputSchema.Properties.builder()
                        .putAllAdditionalProperties(jsonObject(json.writeValueAsString(v.convert(Object.class)))).build());
                case "required" -> {
                    List<String> required = new ArrayList<>();
                    json.readTree(json.writeValueAsString(v.convert(Object.class))).forEach(n -> required.add(n.asString()));
                    required.forEach(sb::addRequired);
                }
                default -> sb.putAdditionalProperty(k, v);
            }
        });
        Tool.Builder tb = Tool.builder().name(spec.name()).description(spec.description()).inputSchema(sb.build());
        if (spec.strict()) {
            tb.strict(true);
        }
        if (last) {
            tb.cacheControl(CACHE);
        }
        return tb.build();
    }

    private Map<String, JsonValue> jsonObject(String raw) {
        JsonNode node = json.readTree(raw.isBlank() ? "{}" : raw);
        if (!node.isObject()) {
            throw new IllegalArgumentException("Expected a JSON object");
        }
        Map<String, Object> map = json.convertValue(node, json.getTypeFactory().constructMapType(LinkedHashMap.class,
                String.class, Object.class));
        Map<String, JsonValue> result = new LinkedHashMap<>();
        map.forEach((k, v) -> result.put(k, JsonValue.from(v)));
        return result;
    }

    // Streaming -----------------------------------------------------------------------------------

    private static final class Block {
        final StringBuilder text = new StringBuilder();
        @Nullable String toolId;
        @Nullable String toolName;
        boolean done;
    }

    @Override
    public AiTurnResult converse(AiRequest request, AiEventListener listener, BooleanSupplier cancelled) {
        MessageCreateParams params = params(request);
        RequestOptions options = RequestOptions.builder().timeout(request.timeout()).build();
        Map<Long, Block> blocks = new TreeMap<>();
        long input = 0, output = 0, cacheWrite = 0, cacheRead = 0;
        boolean usageSeen = false;
        String stop = null;
        String requestId = null;
        try {
            HttpResponseFor<StreamResponse<RawMessageStreamEvent>> raw =
                    client().messages().withRawResponse().createStreaming(params, options);
            requestId = raw.requestId().orElse(null);
            limiter.observe(headerMap(raw.headers()));
            try (StreamResponse<RawMessageStreamEvent> stream = raw.parse()) {
                Iterator<RawMessageStreamEvent> it = stream.stream().iterator();
                while (it.hasNext()) {
                    if (cancelled.getAsBoolean()) {
                        listener.on(new AiEvent.Stopped(AiStopReason.CANCELLED));
                        return result(request, blocks, AiStopReason.CANCELLED,
                                new AiUsage(input, output, cacheWrite, cacheRead), requestId);
                    }
                    RawMessageStreamEvent event = it.next();
                    if (event.isMessageStart()) {
                        Usage u = event.asMessageStart().message().usage();
                        input = u.inputTokens();
                        output = u.outputTokens();
                        cacheWrite = u.cacheCreationInputTokens().orElse(0L);
                        cacheRead = u.cacheReadInputTokens().orElse(0L);
                        usageSeen = true;
                    } else if (event.isContentBlockStart()) {
                        RawContentBlockStartEvent start = event.asContentBlockStart();
                        Block block = new Block();
                        if (start.contentBlock().isToolUse()) {
                            block.toolId = start.contentBlock().asToolUse().id();
                            block.toolName = start.contentBlock().asToolUse().name();
                        } else if (start.contentBlock().isText()) {
                            block.text.append(start.contentBlock().asText().text());
                        }
                        blocks.put(start.index(), block);
                    } else if (event.isContentBlockDelta()) {
                        Block block = blocks.computeIfAbsent(event.asContentBlockDelta().index(), k -> new Block());
                        RawContentBlockDelta delta = event.asContentBlockDelta().delta();
                        if (delta.isText()) {
                            block.text.append(delta.asText().text());
                            listener.on(new AiEvent.TextDelta(delta.asText().text()));
                        } else if (delta.isInputJson()) {
                            block.text.append(delta.asInputJson().partialJson());
                        }
                    } else if (event.isContentBlockStop()) {
                        Block block = blocks.get(event.asContentBlockStop().index());
                        if (block != null) {
                            block.done = true;
                            if (block.toolId != null) {
                                listener.on(new AiEvent.ToolCallReceived(toolCall(block)));
                            }
                        }
                    } else if (event.isMessageDelta()) {
                        var md = event.asMessageDelta();
                        stop = md.delta().stopReason().map(r -> r.asString()).orElse(stop);
                        output = md.usage().outputTokens();
                        input = md.usage().inputTokens().orElse(input);
                        cacheWrite = md.usage().cacheCreationInputTokens().orElse(cacheWrite);
                        cacheRead = md.usage().cacheReadInputTokens().orElse(cacheRead);
                    }
                }
            }
            AiUsage usage = new AiUsage(input, output, cacheWrite, cacheRead);
            listener.on(new AiEvent.UsageReported(usage));
            if (stop == null) {
                throw new AiProviderException("STREAM_INCOMPLETE", "The response stream ended without a stop reason.",
                        true, null, 0, usage, null);
            }
            AiStopReason reason = stopReason(stop);
            listener.on(new AiEvent.Stopped(reason));
            return result(request, blocks, reason, usage, requestId);
        } catch (AiProviderException e) {
            throw e;
        } catch (AnthropicException e) {
            throw map(e, usageSeen ? new AiUsage(input, output, cacheWrite, cacheRead) : null);
        } catch (RuntimeException e) {
            if (e.getCause() instanceof AnthropicException ae) {
                throw map(ae, usageSeen ? new AiUsage(input, output, cacheWrite, cacheRead) : null);
            }
            throw new AiProviderException("PROVIDER_PROTOCOL", "The provider response could not be read.", false, null, 0,
                    usageSeen ? new AiUsage(input, output, cacheWrite, cacheRead) : null, e);
        }
    }

    private AiContent.ToolCall toolCall(Block block) {
        String input = block.text.isEmpty() ? "{}" : block.text.toString();
        return new AiContent.ToolCall(block.toolId, block.toolName, input);
    }

    private AiTurnResult result(AiRequest request, Map<Long, Block> blocks, AiStopReason reason, AiUsage usage,
            @Nullable String requestId) {
        List<AiContent.Block> content = new ArrayList<>();
        for (Block b : blocks.values()) {
            if (b.toolId != null) {
                if (b.done) {
                    content.add(toolCall(b));
                }
            } else if (!b.text.isEmpty()) {
                content.add(new AiContent.Text(b.text.toString()));
            }
        }
        return new AiTurnResult(request.modelId(), content, reason, usage, requestId);
    }

    static AiStopReason stopReason(String raw) {
        return switch (raw) {
            case "end_turn" -> AiStopReason.END_TURN;
            case "tool_use" -> AiStopReason.TOOL_USE;
            case "max_tokens" -> AiStopReason.MAX_TOKENS;
            case "stop_sequence" -> AiStopReason.STOP_SEQUENCE;
            case "pause_turn" -> AiStopReason.PAUSE_TURN;
            case "refusal" -> AiStopReason.REFUSAL;
            case "model_context_window_exceeded" -> AiStopReason.CONTEXT_EXCEEDED;
            default -> AiStopReason.OTHER;
        };
    }

    // Errors --------------------------------------------------------------------------------------

    AiProviderException map(AnthropicException e, @Nullable AiUsage usage) {
        if (e instanceof AnthropicServiceException se) {
            int status = se.statusCode();
            String type = errorType(se);
            Duration retryAfter = retryAfter(headerMap(se.headers()));
            if (status == 429 && retryAfter != null) {
                limiter.pauseFor(retryAfter);
            }
            boolean retryable = status == 408 || status == 429 || status >= 500
                    || "overloaded_error".equals(type) || "api_error".equals(type) || "rate_limit_error".equals(type)
                    || "timeout_error".equals(type);
            if (e instanceof SseException && status == 0) {
                status = 200;
            }
            String code = switch (type == null ? "" : type) {
                case "rate_limit_error" -> "RATE_LIMITED";
                case "overloaded_error" -> "OVERLOADED";
                case "authentication_error" -> "AUTHENTICATION_FAILED";
                case "permission_error" -> "PERMISSION_DENIED";
                case "not_found_error" -> "NOT_FOUND";
                case "invalid_request_error" -> "INVALID_REQUEST";
                case "request_too_large" -> "REQUEST_TOO_LARGE";
                case "billing_error" -> "BILLING";
                case "timeout_error" -> "PROVIDER_TIMEOUT";
                case "api_error" -> "PROVIDER_ERROR";
                default -> status == 429 ? "RATE_LIMITED" : status >= 500 ? "PROVIDER_ERROR" : "PROVIDER_REJECTED";
            };
            log.warn("Provider call failed: status={} type={} retryable={}", status, type, retryable);
            return new AiProviderException(code, "The AI provider returned " + (type == null ? "status " + status : type) + ".",
                    retryable, retryAfter, status, usage, e);
        }
        if (e instanceof AnthropicIoException) {
            return new AiProviderException("PROVIDER_UNREACHABLE", "The AI provider could not be reached or timed out.",
                    true, null, 0, usage, e);
        }
        return new AiProviderException("PROVIDER_PROTOCOL", "The provider response could not be read.", false, null, 0,
                usage, e);
    }

    private @Nullable String errorType(AnthropicServiceException se) {
        try {
            JsonNode body = json.readTree(json.writeValueAsString(se.body().convert(Object.class)));
            JsonNode type = body.path("error").path("type");
            if (type.isString()) {
                return type.asString();
            }
            JsonNode direct = body.path("type");
            return direct.isString() && !"error".equals(direct.asString()) ? direct.asString() : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static @Nullable Duration retryAfter(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> h : headers.entrySet()) {
            if (h.getKey().equalsIgnoreCase("retry-after") && !h.getValue().isEmpty()) {
                try {
                    double seconds = Double.parseDouble(h.getValue().getFirst().trim());
                    return seconds >= 0 ? Duration.ofMillis((long) (seconds * 1000)) : null;
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static Map<String, List<String>> headerMap(Headers headers) {
        Map<String, List<String>> map = new HashMap<>();
        for (String name : headers.names()) {
            map.put(name.toLowerCase(Locale.ROOT), headers.values(name));
        }
        return map;
    }

    // Models --------------------------------------------------------------------------------------

    @Override
    public ModelCheck validateModel(String modelId) {
        try {
            ModelInfo info = client().models().retrieve(modelId);
            return new ModelCheck(true, info.id(), info.displayName(), info.maxInputTokens().orElse(null),
                    info.maxTokens().orElse(null), "Confirmed by the provider's Models API.");
        } catch (NotFoundException e) {
            return new ModelCheck(false, modelId, modelId, null, null, "The provider does not know this model.");
        } catch (AnthropicException e) {
            AiProviderException mapped = map(e, null);
            throw mapped;
        }
    }

    // Test connection (FR-CFG-003) ------------------------------------------------------------------

    @Override
    public String title() {
        return "AI provider (Anthropic)";
    }

    /**
     * Lists one model with the configured key: proves the API is reachable and the key is accepted
     * without sending any project content (BR-50).
     */
    @Override
    public ConnectionCheck.Result check() {
        long start = System.nanoTime();
        try {
            List<ModelInfo> models = client().models().list(ModelListParams.builder().limit(1L).build()).data();
            return ConnectionCheck.Result.ok("The Models API at " + URI.create(properties.baseUrl()).getHost()
                    + " accepted the API key" + (models.isEmpty() ? "" : " (for example " + models.get(0).id() + ")"),
                    Duration.ofNanos(System.nanoTime() - start));
        } catch (AnthropicException e) {
            AiProviderException mapped = map(e, null);
            return ConnectionCheck.Result.failed(mapped.code() + ": " + mapped.getMessage(), Duration.ofNanos(System.nanoTime() - start));
        } catch (RuntimeException e) {
            return ConnectionCheck.Result.failed(e.getClass().getSimpleName(), Duration.ofNanos(System.nanoTime() - start));
        }
    }
}
