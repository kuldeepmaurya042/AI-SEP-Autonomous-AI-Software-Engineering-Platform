package com.aisep.ai.api;

import java.util.List;

/** Provider-neutral conversation content (SDD 6.1). */
public final class AiContent {

    private AiContent() {}

    public enum Role { USER, ASSISTANT }

    /** One block of a message. */
    public sealed interface Block permits Text, ToolCall, ToolResult {}

    /**
     * Text. {@code cacheBreakpoint} marks the end of a stable prefix the provider may cache when it
     * supports prompt caching.
     */
    public record Text(String text, boolean cacheBreakpoint) implements Block {
        public Text(String text) {
            this(text, false);
        }
    }

    /** A tool call the model made; {@code inputJson} is a JSON object. */
    public record ToolCall(String id, String name, String inputJson) implements Block {}

    /** The platform's answer to a tool call. */
    public record ToolResult(String toolCallId, String content, boolean error) implements Block {}

    public record Message(Role role, List<Block> blocks) {
        public Message {
            blocks = List.copyOf(blocks);
            if (blocks.isEmpty()) {
                throw new IllegalArgumentException("A message needs at least one block");
            }
        }

        public static Message user(String text) {
            return new Message(Role.USER, List.of(new Text(text)));
        }
    }

    /** A tool offered to the model, with a JSON schema for its input. */
    public record ToolSpec(String name, String description, String inputSchemaJson, boolean strict) {}
}
