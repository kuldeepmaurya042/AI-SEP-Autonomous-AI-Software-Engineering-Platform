package com.aisep.agent.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Tables of the agent module (migration V202611041000). */
@Repository
public class JdbcAgentStore {

    public record SessionRow(UUID id, UUID projectId, @Nullable UUID taskId, String role, int definitionVersion,
            @Nullable String modelId, UUID requestedBy, @Nullable UUID jobId, String goal, String status, int stepCount,
            String contentScopesJson, @Nullable String detail, Instant createdAt, Instant updatedAt,
            @Nullable Instant finishedAt) {}

    public record MessageRow(UUID id, UUID sessionId, int seq, String role, String contentJson, Instant createdAt) {}

    public record ToolCallRow(UUID id, UUID sessionId, UUID messageId, String toolCallId, String toolKey, String inputJson,
            String decision, @Nullable String denyReason, @Nullable String resultJson, boolean error,
            @Nullable UUID childJobId, Instant createdAt, @Nullable Instant finishedAt) {}

    private final JdbcClient jdbc;

    JdbcAgentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static SessionRow session(ResultSet rs) throws SQLException {
        return new SessionRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("task_id", UUID.class), rs.getString("role"), rs.getInt("definition_version"),
                rs.getString("model_id"), rs.getObject("requested_by", UUID.class), rs.getObject("job_id", UUID.class),
                rs.getString("goal"), rs.getString("status"), rs.getInt("step_count"), rs.getString("content_scopes"),
                rs.getString("detail"), instant(rs, "created_at"), instant(rs, "updated_at"), instant(rs, "finished_at"));
    }

    public void insertSession(SessionRow s) {
        jdbc.sql("""
                        INSERT INTO agent_sessions (id, project_id, task_id, role, definition_version, model_id, requested_by,
                            goal, status, step_count, content_scopes, created_at, updated_at)
                        VALUES (:id, :p, :t, :r, :v, :m, :u, :g, :s, 0, CAST(:cs AS jsonb), :at, :at)
                        """)
                .param("id", s.id()).param("p", s.projectId()).param("t", s.taskId()).param("r", s.role())
                .param("v", s.definitionVersion()).param("m", s.modelId()).param("u", s.requestedBy()).param("g", s.goal())
                .param("s", s.status()).param("cs", s.contentScopesJson()).param("at", ts(s.createdAt())).update();
    }

    public void setJob(UUID sessionId, UUID jobId) {
        jdbc.sql("UPDATE agent_sessions SET job_id = :j WHERE id = :id").param("j", jobId).param("id", sessionId).update();
    }

    public Optional<SessionRow> session(UUID id) {
        return jdbc.sql("SELECT * FROM agent_sessions WHERE id = :id").param("id", id).query((rs, n) -> session(rs))
                .optional();
    }

    public Optional<SessionRow> sessionByJob(UUID jobId) {
        return jdbc.sql("SELECT * FROM agent_sessions WHERE job_id = :j").param("j", jobId).query((rs, n) -> session(rs))
                .optional();
    }

    public List<SessionRow> sessions(UUID projectId, int limit) {
        return jdbc.sql("SELECT * FROM agent_sessions WHERE project_id = :p ORDER BY created_at DESC LIMIT :l")
                .param("p", projectId).param("l", limit).query((rs, n) -> session(rs)).list();
    }

    public Optional<UUID> projectOf(UUID sessionId) {
        return jdbc.sql("SELECT project_id FROM agent_sessions WHERE id = :id").param("id", sessionId).query(UUID.class)
                .optional();
    }

    public void setStatus(UUID id, String status, @Nullable String detail, Instant at, boolean finished) {
        jdbc.sql("UPDATE agent_sessions SET status = :s, detail = :d, updated_at = :at, finished_at = :fa WHERE id = :id")
                .param("s", status).param("d", detail).param("at", ts(at)).param("fa", finished ? ts(at) : null)
                .param("id", id).update();
    }

    public void incrementSteps(UUID id, Instant at) {
        jdbc.sql("UPDATE agent_sessions SET step_count = step_count + 1, updated_at = :at WHERE id = :id")
                .param("at", ts(at)).param("id", id).update();
    }

    public void setContentScopes(UUID id, String scopesJson) {
        jdbc.sql("UPDATE agent_sessions SET content_scopes = CAST(:cs AS jsonb) WHERE id = :id").param("cs", scopesJson)
                .param("id", id).update();
    }

    // Messages --------------------------------------------------------------------------------------

    private static MessageRow message(ResultSet rs) throws SQLException {
        return new MessageRow(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class), rs.getInt("seq"),
                rs.getString("role"), rs.getString("content"), instant(rs, "created_at"));
    }

    public List<MessageRow> messages(UUID sessionId) {
        return jdbc.sql("SELECT * FROM agent_messages WHERE session_id = :s ORDER BY seq").param("s", sessionId)
                .query((rs, n) -> message(rs)).list();
    }

    public MessageRow insertMessage(UUID id, UUID sessionId, String role, String contentJson, Instant at) {
        int seq = jdbc.sql("SELECT COALESCE(max(seq), 0) + 1 FROM agent_messages WHERE session_id = :s").param("s", sessionId)
                .query(Integer.class).single();
        jdbc.sql("INSERT INTO agent_messages (id, session_id, seq, role, content, created_at)"
                        + " VALUES (:id, :s, :seq, :r, CAST(:c AS jsonb), :at)")
                .param("id", id).param("s", sessionId).param("seq", seq).param("r", role).param("c", contentJson)
                .param("at", ts(at)).update();
        return new MessageRow(id, sessionId, seq, role, contentJson, at);
    }

    // Tool calls ------------------------------------------------------------------------------------

    private static ToolCallRow call(ResultSet rs) throws SQLException {
        return new ToolCallRow(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class),
                rs.getObject("message_id", UUID.class), rs.getString("tool_call_id"), rs.getString("tool_key"),
                rs.getString("input"), rs.getString("decision"), rs.getString("deny_reason"), rs.getString("result"),
                rs.getBoolean("is_error"), rs.getObject("child_job_id", UUID.class), instant(rs, "created_at"),
                instant(rs, "finished_at"));
    }

    public List<ToolCallRow> toolCalls(UUID sessionId) {
        return jdbc.sql("SELECT * FROM agent_tool_calls WHERE session_id = :s ORDER BY created_at, tool_call_id")
                .param("s", sessionId).query((rs, n) -> call(rs)).list();
    }

    public Optional<ToolCallRow> toolCall(UUID sessionId, String toolCallId) {
        return jdbc.sql("SELECT * FROM agent_tool_calls WHERE session_id = :s AND tool_call_id = :c").param("s", sessionId)
                .param("c", toolCallId).query((rs, n) -> call(rs)).optional();
    }

    public void insertToolCall(ToolCallRow c) {
        jdbc.sql("""
                        INSERT INTO agent_tool_calls (id, session_id, message_id, tool_call_id, tool_key, input, decision,
                            deny_reason, result, is_error, child_job_id, created_at, finished_at)
                        VALUES (:id, :s, :m, :c, :k, CAST(:i AS jsonb), :d, :dr, CAST(:r AS jsonb), :e, :cj, :at, :fa)
                        """)
                .param("id", c.id()).param("s", c.sessionId()).param("m", c.messageId()).param("c", c.toolCallId())
                .param("k", c.toolKey()).param("i", c.inputJson()).param("d", c.decision()).param("dr", c.denyReason())
                .param("r", c.resultJson()).param("e", c.error()).param("cj", c.childJobId()).param("at", ts(c.createdAt()))
                .param("fa", c.finishedAt() == null ? null : ts(c.finishedAt())).update();
    }

    public void completeToolCall(UUID id, String resultJson, boolean error, @Nullable UUID childJobId, Instant at) {
        jdbc.sql("UPDATE agent_tool_calls SET result = CAST(:r AS jsonb), is_error = :e, child_job_id = :cj,"
                        + " finished_at = :at WHERE id = :id")
                .param("r", resultJson).param("e", error).param("cj", childJobId).param("at", ts(at)).param("id", id)
                .update();
    }

    public void setChildJob(UUID id, UUID childJobId) {
        jdbc.sql("UPDATE agent_tool_calls SET child_job_id = :cj WHERE id = :id").param("cj", childJobId).param("id", id)
                .update();
    }
}
