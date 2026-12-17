package com.aisep.agent.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 4: agent sessions (FR-DSH-001). */
@Component
class AgentDashboard implements Dashboard.AdminIndicatorSource {

    private final JdbcClient jdbc;
    private final Clock clock;

    AgentDashboard(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Indicator indicator() {
        long[] c = jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status IN ('QUEUED','RUNNING')),
                               count(*) FILTER (WHERE status IN ('PAUSED_BUDGET','BLOCKED_OPT_IN','PAUSED_PROVIDER')),
                               count(*) FILTER (WHERE status IN ('FAILED','STEP_LIMIT','CANCELLED_PERMISSION') AND updated_at >= :since),
                               count(*) FILTER (WHERE status = 'COMPLETED' AND updated_at >= :since)
                        FROM agent_sessions
                        """)
                .param("since", Timestamp.from(clock.instant().minus(Duration.ofHours(24))))
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)}).single();
        Status status = c[2] > 0 || c[1] > 0 ? Status.WARNING : Status.OK;
        return new Indicator("agent-sessions", "Agent sessions", status, c[0] + " active",
                List.of(Metric.of("Waiting (budget or opt-in)", c[1]), Metric.of("Failed or stopped, last 24 h", c[2]),
                        Metric.of("Completed, last 24 h", c[3])),
                null, 4);
    }
}
