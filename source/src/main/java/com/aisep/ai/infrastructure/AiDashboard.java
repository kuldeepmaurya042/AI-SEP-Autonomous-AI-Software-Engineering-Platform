package com.aisep.ai.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.access.api.Operation;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 5 (AI spend) and user panel 10 (own AI usage) (FR-DSH-001, FR-DSH-002, FR-AIU-*). */
final class AiDashboard {

    private AiDashboard() {}

    static YearMonth month(Clock clock) {
        return YearMonth.from(clock.instant().atOffset(ZoneOffset.UTC));
    }

    static Instant start(YearMonth m) {
        return m.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    static String usd(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString() + " USD";
    }

    @Component
    static class Spend implements Dashboard.AdminIndicatorSource {
        private final JdbcClient jdbc;
        private final AiProperties properties;
        private final Clock clock;

        Spend(JdbcClient jdbc, AiProperties properties, Clock clock) {
            this.jdbc = jdbc;
            this.properties = properties;
            this.clock = clock;
        }

        @Override
        public Indicator indicator() {
            YearMonth m = month(clock);
            Object[] r = jdbc.sql("""
                            SELECT coalesce(sum(cost), 0), count(*), count(*) FILTER (WHERE outcome = 'FAILED')
                            FROM ai_usage_records WHERE occurred_at >= :from AND occurred_at < :to
                            """)
                    .param("from", Timestamp.from(start(m))).param("to", Timestamp.from(start(m.plusMonths(1))))
                    .query((rs, n) -> new Object[] {rs.getBigDecimal(1), rs.getLong(2), rs.getLong(3)}).single();
            long warned = jdbc.sql("SELECT count(*) FROM ai_budget_alerts WHERE period = :p AND level < 100").param("p", m.toString())
                    .query(Long.class).single();
            long reached = jdbc.sql("SELECT count(*) FROM ai_budget_alerts WHERE period = :p AND level = 100").param("p", m.toString())
                    .query(Long.class).single();
            Status status = !properties.keyConfigured() || reached > 0 ? Status.ALERT : warned > 0 ? Status.WARNING : Status.OK;
            return new Indicator("ai-spend", "AI usage this month", status, usd((BigDecimal) r[0]),
                    List.of(Metric.of("Calls", (Long) r[1]), Metric.of("Failed calls", (Long) r[2]),
                            Metric.of("Budgets past warning", warned), Metric.of("Budgets used up", reached),
                            new Metric("Anthropic API key", properties.keyConfigured() ? "Configured" : "Not configured")),
                    "/admin/ai", 5);
        }
    }

    @Component
    static class MyUsage implements Dashboard.UserPanelSource {
        private final JdbcClient jdbc;
        private final Clock clock;

        MyUsage(JdbcClient jdbc, Clock clock) {
            this.jdbc = jdbc;
            this.clock = clock;
        }

        @Override
        public @Nullable Operation projectOperation() {
            return null;
        }

        @Override
        public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
            YearMonth m = month(clock);
            BigDecimal spent = jdbc.sql("SELECT coalesce(sum(cost), 0) FROM ai_usage_records WHERE user_id = :u AND occurred_at >= :from"
                            + " AND occurred_at < :to")
                    .param("u", userId).param("from", Timestamp.from(start(m))).param("to", Timestamp.from(start(m.plusMonths(1))))
                    .query(BigDecimal.class).single();
            Object[] budget = jdbc.sql("SELECT monthly_limit, warn_percent FROM ai_budgets WHERE scope = 'USER' AND subject_id = :u")
                    .param("u", userId).query((rs, n) -> new Object[] {rs.getBigDecimal(1), rs.getInt(2)}).optional().orElse(null);
            List<Row> rows = new ArrayList<>();
            if (budget == null) {
                rows.add(new Row("Spent in " + m, usd(spent) + " · no personal budget set", Status.INFO, null));
            } else {
                BigDecimal limit = (BigDecimal) budget[0];
                int pct = limit.signum() == 0 ? 100 : spent.multiply(BigDecimal.valueOf(100)).divide(limit, 0, RoundingMode.HALF_UP).intValue();
                Status s = pct >= 100 ? Status.ALERT : pct >= (Integer) budget[1] ? Status.WARNING : Status.OK;
                rows.add(new Row("Spent in " + m, usd(spent) + " of " + usd(limit) + " (" + pct + "%)", s, null));
            }
            return Dashboard.panel("my-ai-usage", "My AI usage", rows, "", 10);
        }
    }
}
