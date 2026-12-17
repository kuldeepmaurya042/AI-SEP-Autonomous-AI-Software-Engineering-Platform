package com.aisep.agent.spi;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Tools a module offers to agents (SDD 2.3, 6.4). The module that owns the data implements the
 * tool; the agent runtime offers it only to roles whose definition lists it and runs the access
 * decision for {@link Tool#operation()} before every call (FR-AI-009, -010). Results from content
 * the platform did not write itself are returned as untrusted data and reach the model wrapped in
 * delimited blocks (SEC-40).
 */
public interface ToolProvider {

    /**
     * A tool definition.
     *
     * @param key catalogue key, unique across the application
     * @param inputSchemaJson JSON schema of the input object
     * @param operation the operation checked for the session's requester before each call
     * @param contentScopes opt-in scopes of project content the tool returns to the model
     */
    record Tool(String key, String description, String inputSchemaJson, Operation operation,
            Set<ContentScope> contentScopes) {

        public Tool {
            contentScopes = Set.copyOf(contentScopes);
        }
    }

    /** One call, already authorised by the guard. {@code inputJson} is a JSON object. */
    record Invocation(UUID sessionId, UUID jobId, UUID projectId, UUID userId, String role, String toolKey,
            String inputJson) {}

    /**
     * The answer to a call.
     *
     * @param untrusted true when {@code content} comes from documents, files, external systems or
     *     tool output rather than from the platform itself
     * @param source short name of where the content came from, e.g. {@code document}
     * @param ref a reference to the content, e.g. {@code req.pdf v2 page 3}
     * @param childJobId set when the tool started a job and its final answer comes from {@link
     *     #childFinished} once that job ends
     */
    record Result(String content, boolean error, boolean untrusted, String source, String ref,
            Set<ContentScope> contentScopes, @Nullable UUID childJobId) {

        public Result {
            contentScopes = Set.copyOf(contentScopes);
        }

        /** A message written by the platform (e.g. what was saved). */
        public static Result platform(String content) {
            return new Result(content, false, false, "platform", "", Set.of(), null);
        }

        /** Content from documents, files or external systems: delivered as untrusted data. */
        public static Result data(String content, String source, String ref, Set<ContentScope> scopes) {
            return new Result(content, false, true, source, ref, scopes, null);
        }

        /** A refusal or failure the model should see. */
        public static Result error(String message) {
            return new Result(message, true, false, "platform", "", Set.of(), null);
        }

        /** The tool started a job; the session waits for it and then asks {@link #childFinished}. */
        public static Result started(UUID childJobId, String content) {
            return new Result(content, false, false, "platform", "", Set.of(), childJobId);
        }
    }

    List<Tool> tools();

    Result execute(Invocation invocation);

    /** The final answer after a job started by {@link Result#started} ended with {@code status}. */
    default Result childFinished(Invocation invocation, UUID childJobId, String status, @Nullable String resultJson) {
        return "SUCCEEDED".equals(status)
                ? Result.platform("The job finished: " + (resultJson == null ? "{}" : resultJson))
                : Result.error("The job ended with status " + status + ".");
    }
}
