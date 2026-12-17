package com.aisep.execution.application;

import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.agent.spi.ToolProvider;
import com.aisep.execution.infrastructure.JdbcExecutionStore.RunRow;
import com.aisep.shared.AisepException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sandbox tools for agents (SDD 6.4, 8.3). Agents never pass commands: {@code run_build} and
 * {@code run_command} run the project's configured build or test commands in the sandbox, as a
 * child job of the session (Q4, FR-EXE-001). Results come only from the platform (BR-12); the log
 * tail reaches the model as untrusted data. The run's purpose follows the agent role, so developer
 * evidence stays apart from test-stage evidence (FR-AGT-006).
 */
@Component
class ExecutionTools implements ToolProvider {

    static final int LOG_TAIL_BYTES = 12_000;
    private static final Map<String, String> PURPOSES = Map.of(
            "DEVELOPER", "DEVELOPER", "TESTER", "TEST_STAGE", "SECURITY_TESTER", "SECURITY_STAGE");

    private final RunService runs;
    private final JsonMapper json;

    ExecutionTools(RunService runs, JsonMapper json) {
        this.runs = runs;
        this.json = json;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("run_build", "Runs the project's configured build commands in the isolated sandbox on the current"
                        + " working copy. A Developer build takes source changes the build makes back into the working copy."
                        + " Waits for the result: status, exit code and the end of the log.",
                        "{\"type\":\"object\",\"properties\":{}}", Operation.BUILD_RUN, Set.of()),
                new Tool("run_command", "Runs one of the project's configured command profiles in the sandbox:"
                        + " 'build' or 'test'. Arbitrary commands are not accepted.", """
                        {"type":"object","properties":{"profile":{"type":"string","enum":["build","test"]}},
                         "required":["profile"]}""", Operation.SANDBOX_RUN, Set.of()));
    }

    @Override
    public Result execute(Invocation invocation) {
        RunService.Kind kind;
        if ("run_build".equals(invocation.toolKey())) {
            kind = RunService.Kind.BUILD;
        } else {
            JsonNode in = json.readTree(invocation.inputJson());
            String profile = in.path("profile").asString("");
            kind = switch (profile) {
                case "build" -> RunService.Kind.BUILD;
                case "test" -> RunService.Kind.TEST;
                default -> null;
            };
            if (kind == null) {
                return Result.error("Not run: profile must be 'build' or 'test'.");
            }
        }
        String purpose = PURPOSES.get(invocation.role());
        if (purpose == null) {
            return Result.error("Not run: the " + invocation.role() + " role does not run the sandbox.");
        }
        try {
            RunService.Started started = runs.start(invocation.userId(), invocation.projectId(), kind, null,
                    "tool:" + invocation.sessionId() + ":" + invocation.toolKey() + ":" + UUID.randomUUID(), purpose,
                    invocation.sessionId(), invocation.jobId());
            return Result.started(started.jobId(), "Run " + started.runId() + " started.");
        } catch (AisepException e) {
            return Result.error("Not run: " + e.getMessage());
        }
    }

    @Override
    public Result childFinished(Invocation invocation, UUID childJobId, String status, @Nullable String resultJson) {
        RunRow run = runs.runByJob(childJobId).orElse(null);
        if (run == null) {
            return Result.error("The run job ended with status " + status + " and left no run record.");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Run ").append(run.id()).append(" (").append(run.kind().toLowerCase(java.util.Locale.ROOT))
                .append("): ").append(run.outcome() == null ? run.status() : run.outcome());
        if (run.exitCode() != null) {
            sb.append(", exit code ").append(run.exitCode());
        }
        if (run.detail() != null) {
            sb.append(". ").append(run.detail());
        }
        String tail = logTail(run.id());
        if (tail == null) {
            return Result.platform(sb.append(". No log was stored.").toString());
        }
        return new Result(sb + "\nEnd of the log follows (output of the project's own commands):\n" + tail,
                !("EXITED".equals(run.outcome()) && Integer.valueOf(0).equals(run.exitCode())), true, "sandbox log", "run " + run.id(),
                Set.of(ContentScope.SOURCE_CODE), null);
    }

    private @Nullable String logTail(UUID runId) {
        try (InputStream in = runs.openLog(runId)) {
            byte[] all = in.readAllBytes();
            int from = Math.max(0, all.length - LOG_TAIL_BYTES);
            String text = new String(all, from, all.length - from, StandardCharsets.UTF_8);
            return from > 0 ? "[… " + from + " earlier bytes omitted]\n" + text : text;
        } catch (AisepException | IOException e) {
            return null;
        }
    }
}
