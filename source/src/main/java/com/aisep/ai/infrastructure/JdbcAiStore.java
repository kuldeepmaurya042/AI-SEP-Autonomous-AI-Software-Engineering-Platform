package com.aisep.ai.infrastructure;

import java.math.BigDecimal;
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

/** Tables of the AI module (migration V202611021000). */
@Repository
public class JdbcAiStore {

    public record ModelRow(String modelId, String displayName, @Nullable Integer contextWindow,
            @Nullable Integer maxOutputTokens, boolean active, @Nullable Instant validatedAt,
            @Nullable String validationDetail, UUID createdBy, Instant createdAt, Instant updatedAt) {}

    public record PriceRow(UUID id, String modelId, String currency, BigDecimal inputPerMtok, BigDecimal outputPerMtok,
            BigDecimal cacheWritePerMtok, BigDecimal cacheReadPerMtok, Instant effectiveFrom, UUID createdBy,
            Instant createdAt) {}

    public record DefinitionRow(String role, String displayName, int activeVersion, @Nullable UUID updatedBy,
            Instant updatedAt) {}

    public record VersionRow(UUID id, String role, int versionNo, String systemPrompt, String allowedToolsJson,
            @Nullable String modelId, int maxSteps, int maxOutputTokens, int turnTimeoutSeconds, String notes,
            @Nullable UUID createdBy, Instant createdAt) {}

    public record UsageRow(UUID id, Instant occurredAt, UUID userId, @Nullable UUID projectId, @Nullable UUID jobId,
            String agentRole, String modelId, long inputTokens, long outputTokens, long cacheWriteTokens,
            long cacheReadTokens, BigDecimal cost, String currency, @Nullable UUID priceId,
            @Nullable String providerRequestId, String outcome, @Nullable String correlationId) {}

    public record BudgetRow(String scope, UUID subjectId, BigDecimal monthlyLimit, int warnPercent, UUID updatedBy,
            Instant updatedAt) {}

    public record UsageTotal(String key, long calls, long inputTokens, long outputTokens, long cacheWriteTokens,
            long cacheReadTokens, BigDecimal cost) {}

    private final JdbcClient jdbc;

    JdbcAiStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static @Nullable UUID uuid(ResultSet rs, String col) throws SQLException {
        return rs.getObject(col, UUID.class);
    }

    private static @Nullable Integer integer(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    // Models ----------------------------------------------------------------------------------------

    private static ModelRow model(ResultSet rs) throws SQLException {
        return new ModelRow(rs.getString("model_id"), rs.getString("display_name"), integer(rs, "context_window"),
                integer(rs, "max_output_tokens"), rs.getBoolean("active"), instant(rs, "validated_at"),
                rs.getString("validation_detail"), uuid(rs, "created_by"), instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    public List<ModelRow> models() {
        return jdbc.sql("SELECT * FROM ai_models ORDER BY model_id").query((rs, n) -> model(rs)).list();
    }

    public Optional<ModelRow> model(String modelId) {
        return jdbc.sql("SELECT * FROM ai_models WHERE model_id = :m").param("m", modelId).query((rs, n) -> model(rs))
                .optional();
    }

    public void insertModel(ModelRow m) {
        jdbc.sql("""
                        INSERT INTO ai_models (model_id, display_name, context_window, max_output_tokens, active, validated_at,
                            validation_detail, created_by, created_at, updated_at)
                        VALUES (:m, :d, :cw, :mo, :a, :va, :vd, :by, :at, :at)
                        """)
                .param("m", m.modelId()).param("d", m.displayName()).param("cw", m.contextWindow())
                .param("mo", m.maxOutputTokens()).param("a", m.active())
                .param("va", m.validatedAt() == null ? null : ts(m.validatedAt())).param("vd", m.validationDetail())
                .param("by", m.createdBy()).param("at", ts(m.createdAt())).update();
    }

    public void updateModel(String modelId, String displayName, @Nullable Integer contextWindow,
            @Nullable Integer maxOutputTokens, boolean active, Instant at) {
        jdbc.sql("""
                        UPDATE ai_models SET display_name = :d, context_window = :cw, max_output_tokens = :mo, active = :a,
                            updated_at = :at WHERE model_id = :m
                        """)
                .param("d", displayName).param("cw", contextWindow).param("mo", maxOutputTokens).param("a", active)
                .param("at", ts(at)).param("m", modelId).update();
    }

    public void setValidation(String modelId, @Nullable Instant at, String detail) {
        jdbc.sql("UPDATE ai_models SET validated_at = :va, validation_detail = :vd, updated_at = now() WHERE model_id = :m")
                .param("va", at == null ? null : ts(at)).param("vd", detail).param("m", modelId).update();
    }

    // Prices ----------------------------------------------------------------------------------------

    private static PriceRow price(ResultSet rs) throws SQLException {
        return new PriceRow(uuid(rs, "id"), rs.getString("model_id"), rs.getString("currency"),
                rs.getBigDecimal("input_per_mtok"), rs.getBigDecimal("output_per_mtok"),
                rs.getBigDecimal("cache_write_per_mtok"), rs.getBigDecimal("cache_read_per_mtok"),
                instant(rs, "effective_from"), uuid(rs, "created_by"), instant(rs, "created_at"));
    }

    public List<PriceRow> prices(@Nullable String modelId) {
        return jdbc.sql("SELECT * FROM model_prices WHERE (CAST(:m AS text) IS NULL OR model_id = :m)"
                        + " ORDER BY model_id, effective_from DESC")
                .param("m", modelId).query((rs, n) -> price(rs)).list();
    }

    public Optional<PriceRow> priceAt(String modelId, Instant at) {
        return jdbc.sql("SELECT * FROM model_prices WHERE model_id = :m AND effective_from <= :at"
                        + " ORDER BY effective_from DESC LIMIT 1")
                .param("m", modelId).param("at", ts(at)).query((rs, n) -> price(rs)).optional();
    }

    public void insertPrice(PriceRow p) {
        jdbc.sql("""
                        INSERT INTO model_prices (id, model_id, currency, input_per_mtok, output_per_mtok, cache_write_per_mtok,
                            cache_read_per_mtok, effective_from, created_by, created_at)
                        VALUES (:id, :m, :c, :i, :o, :cw, :cr, :ef, :by, :at)
                        """)
                .param("id", p.id()).param("m", p.modelId()).param("c", p.currency()).param("i", p.inputPerMtok())
                .param("o", p.outputPerMtok()).param("cw", p.cacheWritePerMtok()).param("cr", p.cacheReadPerMtok())
                .param("ef", ts(p.effectiveFrom())).param("by", p.createdBy()).param("at", ts(p.createdAt())).update();
    }

    // Agent definitions -----------------------------------------------------------------------------

    private static DefinitionRow definition(ResultSet rs) throws SQLException {
        return new DefinitionRow(rs.getString("role"), rs.getString("display_name"), rs.getInt("active_version"),
                uuid(rs, "updated_by"), instant(rs, "updated_at"));
    }

    private static VersionRow version(ResultSet rs) throws SQLException {
        return new VersionRow(uuid(rs, "id"), rs.getString("role"), rs.getInt("version_no"), rs.getString("system_prompt"),
                rs.getString("allowed_tools"), rs.getString("model_id"), rs.getInt("max_steps"),
                rs.getInt("max_output_tokens"), rs.getInt("turn_timeout_seconds"), rs.getString("notes"),
                uuid(rs, "created_by"), instant(rs, "created_at"));
    }

    public List<DefinitionRow> definitions() {
        return jdbc.sql("SELECT * FROM agent_definitions ORDER BY role").query((rs, n) -> definition(rs)).list();
    }

    public Optional<DefinitionRow> lockDefinition(String role) {
        return jdbc.sql("SELECT * FROM agent_definitions WHERE role = :r FOR UPDATE").param("r", role)
                .query((rs, n) -> definition(rs)).optional();
    }

    public Optional<DefinitionRow> definition(String role) {
        return jdbc.sql("SELECT * FROM agent_definitions WHERE role = :r").param("r", role)
                .query((rs, n) -> definition(rs)).optional();
    }

    public List<VersionRow> versions(String role) {
        return jdbc.sql("SELECT * FROM agent_definition_versions WHERE role = :r ORDER BY version_no DESC").param("r", role)
                .query((rs, n) -> version(rs)).list();
    }

    public Optional<VersionRow> version(String role, int versionNo) {
        return jdbc.sql("SELECT * FROM agent_definition_versions WHERE role = :r AND version_no = :v").param("r", role)
                .param("v", versionNo).query((rs, n) -> version(rs)).optional();
    }

    public int nextVersion(String role) {
        return jdbc.sql("SELECT COALESCE(max(version_no), 0) + 1 FROM agent_definition_versions WHERE role = :r")
                .param("r", role).query(Integer.class).single();
    }

    public void insertVersion(VersionRow v) {
        jdbc.sql("""
                        INSERT INTO agent_definition_versions (id, role, version_no, system_prompt, allowed_tools, model_id,
                            max_steps, max_output_tokens, turn_timeout_seconds, notes, created_by, created_at)
                        VALUES (:id, :r, :v, :sp, CAST(:t AS jsonb), :m, :ms, :mo, :tt, :n, :by, :at)
                        """)
                .param("id", v.id()).param("r", v.role()).param("v", v.versionNo()).param("sp", v.systemPrompt())
                .param("t", v.allowedToolsJson()).param("m", v.modelId()).param("ms", v.maxSteps())
                .param("mo", v.maxOutputTokens()).param("tt", v.turnTimeoutSeconds()).param("n", v.notes())
                .param("by", v.createdBy()).param("at", ts(v.createdAt())).update();
    }

    public void setActiveVersion(String role, int versionNo, UUID by, Instant at) {
        jdbc.sql("UPDATE agent_definitions SET active_version = :v, updated_by = :by, updated_at = :at WHERE role = :r")
                .param("v", versionNo).param("by", by).param("at", ts(at)).param("r", role).update();
    }

    // Usage -----------------------------------------------------------------------------------------

    private static UsageRow usage(ResultSet rs) throws SQLException {
        return new UsageRow(uuid(rs, "id"), instant(rs, "occurred_at"), uuid(rs, "user_id"), uuid(rs, "project_id"),
                uuid(rs, "job_id"), rs.getString("agent_role"), rs.getString("model_id"), rs.getLong("input_tokens"),
                rs.getLong("output_tokens"), rs.getLong("cache_write_tokens"), rs.getLong("cache_read_tokens"),
                rs.getBigDecimal("cost"), rs.getString("currency"), uuid(rs, "price_id"),
                rs.getString("provider_request_id"), rs.getString("outcome"), rs.getString("correlation_id"));
    }

    public void insertUsage(UsageRow u) {
        jdbc.sql("""
                        INSERT INTO ai_usage_records (id, occurred_at, user_id, project_id, job_id, agent_role, model_id,
                            input_tokens, output_tokens, cache_write_tokens, cache_read_tokens, cost, currency, price_id,
                            provider_request_id, outcome, correlation_id)
                        VALUES (:id, :at, :u, :p, :j, :a, :m, :i, :o, :cw, :cr, :c, :cur, :pr, :rq, :oc, :cid)
                        """)
                .param("id", u.id()).param("at", ts(u.occurredAt())).param("u", u.userId()).param("p", u.projectId())
                .param("j", u.jobId()).param("a", u.agentRole()).param("m", u.modelId()).param("i", u.inputTokens())
                .param("o", u.outputTokens()).param("cw", u.cacheWriteTokens()).param("cr", u.cacheReadTokens())
                .param("c", u.cost()).param("cur", u.currency()).param("pr", u.priceId())
                .param("rq", u.providerRequestId()).param("oc", u.outcome()).param("cid", u.correlationId()).update();
    }

    public List<UsageRow> usage(Instant from, Instant to, @Nullable UUID userId, @Nullable UUID projectId, int limit) {
        return jdbc.sql("""
                        SELECT * FROM ai_usage_records WHERE occurred_at >= :f AND occurred_at < :t
                          AND (CAST(:u AS uuid) IS NULL OR user_id = :u) AND (CAST(:p AS uuid) IS NULL OR project_id = :p)
                        ORDER BY occurred_at DESC LIMIT :l
                        """)
                .param("f", ts(from)).param("t", ts(to)).param("u", userId).param("p", projectId).param("l", limit)
                .query((rs, n) -> usage(rs)).list();
    }

    /** Totals grouped by one column: {@code user_id}, {@code project_id}, {@code agent_role} or {@code model_id}. */
    public List<UsageTotal> totals(String column, Instant from, Instant to) {
        if (!List.of("user_id", "project_id", "agent_role", "model_id").contains(column)) {
            throw new IllegalArgumentException(column);
        }
        return jdbc.sql("SELECT COALESCE(CAST(" + column + " AS text), '') AS k, count(*) AS calls, sum(input_tokens) AS i,"
                        + " sum(output_tokens) AS o, sum(cache_write_tokens) AS cw, sum(cache_read_tokens) AS cr, sum(cost) AS c"
                        + " FROM ai_usage_records WHERE occurred_at >= :f AND occurred_at < :t GROUP BY 1 ORDER BY c DESC")
                .param("f", ts(from)).param("t", ts(to))
                .query((rs, n) -> new UsageTotal(rs.getString("k"), rs.getLong("calls"), rs.getLong("i"), rs.getLong("o"),
                        rs.getLong("cw"), rs.getLong("cr"), rs.getBigDecimal("c")))
                .list();
    }

    public BigDecimal spent(String scope, UUID subjectId, Instant from, Instant to) {
        String column = "USER".equals(scope) ? "user_id" : "project_id";
        return jdbc.sql("SELECT COALESCE(sum(cost), 0) FROM ai_usage_records WHERE " + column
                        + " = :s AND occurred_at >= :f AND occurred_at < :t")
                .param("s", subjectId).param("f", ts(from)).param("t", ts(to)).query(BigDecimal.class).single();
    }

    // Budgets ---------------------------------------------------------------------------------------

    private static BudgetRow budget(ResultSet rs) throws SQLException {
        return new BudgetRow(rs.getString("scope"), uuid(rs, "subject_id"), rs.getBigDecimal("monthly_limit"),
                rs.getInt("warn_percent"), uuid(rs, "updated_by"), instant(rs, "updated_at"));
    }

    public List<BudgetRow> budgets() {
        return jdbc.sql("SELECT * FROM ai_budgets ORDER BY scope, subject_id").query((rs, n) -> budget(rs)).list();
    }

    public Optional<BudgetRow> budget(String scope, UUID subjectId) {
        return jdbc.sql("SELECT * FROM ai_budgets WHERE scope = :sc AND subject_id = :s").param("sc", scope)
                .param("s", subjectId).query((rs, n) -> budget(rs)).optional();
    }

    public void upsertBudget(BudgetRow b) {
        jdbc.sql("""
                        INSERT INTO ai_budgets (scope, subject_id, monthly_limit, warn_percent, updated_by, updated_at)
                        VALUES (:sc, :s, :l, :w, :by, :at)
                        ON CONFLICT (scope, subject_id) DO UPDATE SET monthly_limit = :l, warn_percent = :w,
                            updated_by = :by, updated_at = :at
                        """)
                .param("sc", b.scope()).param("s", b.subjectId()).param("l", b.monthlyLimit()).param("w", b.warnPercent())
                .param("by", b.updatedBy()).param("at", ts(b.updatedAt())).update();
    }

    public int deleteBudget(String scope, UUID subjectId) {
        return jdbc.sql("DELETE FROM ai_budgets WHERE scope = :sc AND subject_id = :s").param("sc", scope)
                .param("s", subjectId).update();
    }

    /** Serialises budget checks for one subject inside the current transaction. */
    public void lockSubject(String scope, UUID subjectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "ai-budget:" + scope + ":" + subjectId)
                .query((rs, n) -> 1).list();
    }

    public BigDecimal reserved(String scope, UUID subjectId, Instant now) {
        String column = "USER".equals(scope) ? "user_id" : "project_id";
        return jdbc.sql("SELECT COALESCE(sum(amount), 0) FROM ai_budget_reservations WHERE " + column
                        + " = :s AND expires_at > :now")
                .param("s", subjectId).param("now", ts(now)).query(BigDecimal.class).single();
    }

    public void insertReservation(UUID id, UUID userId, @Nullable UUID projectId, BigDecimal amount, Instant at,
            Instant expires) {
        jdbc.sql("INSERT INTO ai_budget_reservations (id, user_id, project_id, amount, created_at, expires_at)"
                        + " VALUES (:id, :u, :p, :a, :at, :ex)")
                .param("id", id).param("u", userId).param("p", projectId).param("a", amount).param("at", ts(at))
                .param("ex", ts(expires)).update();
    }

    public void deleteReservation(UUID id) {
        jdbc.sql("DELETE FROM ai_budget_reservations WHERE id = :id").param("id", id).update();
    }

    public int deleteExpiredReservations(Instant now) {
        return jdbc.sql("DELETE FROM ai_budget_reservations WHERE expires_at <= :now").param("now", ts(now)).update();
    }

    /** True when this alert was not recorded before (once per budget, period and level). */
    public boolean insertAlert(String scope, UUID subjectId, String period, int level, Instant at) {
        return jdbc.sql("INSERT INTO ai_budget_alerts (scope, subject_id, period, level, created_at)"
                        + " VALUES (:sc, :s, :p, :l, :at) ON CONFLICT DO NOTHING")
                .param("sc", scope).param("s", subjectId).param("p", period).param("l", level).param("at", ts(at))
                .update() == 1;
    }
}
