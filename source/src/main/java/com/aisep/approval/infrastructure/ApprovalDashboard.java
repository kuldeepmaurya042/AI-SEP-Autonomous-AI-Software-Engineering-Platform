package com.aisep.approval.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.access.api.Operation;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 7 (pending approvals) and user panel 3 (approvals awaiting the user) (FR-DSH-001/002). */
final class ApprovalDashboard {

    private ApprovalDashboard() {}

    static String checkpoint(String c) {
        String s = c.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    @Component
    static class Pending implements Dashboard.AdminIndicatorSource {
        private final JdbcClient jdbc;
        private final Clock clock;

        Pending(JdbcClient jdbc, Clock clock) {
            this.jdbc = jdbc;
            this.clock = clock;
        }

        @Override
        public Indicator indicator() {
            Object[] r = jdbc.sql("SELECT count(*), min(requested_at), count(DISTINCT project_id) FROM approvals WHERE decision = 'PENDING'")
                    .query((rs, n) -> new Object[] {rs.getLong(1), rs.getTimestamp(2), rs.getLong(3)}).single();
            long n = (Long) r[0];
            long hours = r[1] == null ? 0 : Duration.between(((Timestamp) r[1]).toInstant(), clock.instant()).toHours();
            return new Indicator("approvals", "Pending approvals", hours > 72 ? Status.WARNING : n > 0 ? Status.INFO : Status.OK,
                    n + " pending", List.of(Metric.of("Projects", (Long) r[2]), new Metric("Oldest waiting", n == 0 ? "—" : hours + " h")),
                    null, 7);
        }
    }

    @Component
    static class AwaitingMe implements Dashboard.UserPanelSource {
        private final JdbcClient jdbc;

        AwaitingMe(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public Operation projectOperation() {
            return Operation.CHECKPOINT_DECIDE;
        }

        @Override
        public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
            List<Row> rows = List.of();
            if (!projects.isEmpty()) {
                Map<UUID, VisibleProject> byId = projects.stream().collect(Collectors.toMap(VisibleProject::id, Function.identity()));
                rows = jdbc.sql("SELECT project_id, checkpoint, summary FROM approvals WHERE decision = 'PENDING' AND project_id IN (:p)"
                                + " ORDER BY requested_at")
                        .param("p", byId.keySet())
                        .query((rs, n) -> {
                            UUID p = rs.getObject(1, UUID.class);
                            return new Row(checkpoint(rs.getString(2)) + " · " + byId.get(p).label(), rs.getString(3), Status.WARNING,
                                    "/projects/" + p + "/approvals");
                        }).list();
            }
            return Dashboard.panel("awaiting-decision", "Awaiting my decision", rows, "Nothing awaits your decision.", 3);
        }
    }
}
