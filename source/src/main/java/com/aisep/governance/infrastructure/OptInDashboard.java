package com.aisep.governance.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 6: cloud AI opt-in requests (FR-DSH-001, FR-AIG-*). */
@Component
class OptInDashboard implements Dashboard.AdminIndicatorSource {

    private final JdbcClient jdbc;
    private final Clock clock;

    OptInDashboard(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Indicator indicator() {
        Object[] r = jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status = 'REQUESTED'), min(requested_at) FILTER (WHERE status = 'REQUESTED'),
                               count(*) FILTER (WHERE status = 'APPROVED')
                        FROM project_optins
                        """)
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getTimestamp(2), rs.getLong(3)}).single();
        long pending = (Long) r[0];
        String oldest = r[1] == null ? "—" : Duration.between(((java.sql.Timestamp) r[1]).toInstant(), clock.instant()).toHours() + " h";
        return new Indicator("opt-ins", "Opt-in requests", pending > 0 ? Status.WARNING : Status.OK, pending + " awaiting decision",
                List.of(new Metric("Oldest waiting", oldest), Metric.of("Approved scopes in force", (Long) r[2])),
                "/admin/governance", 6);
    }
}
