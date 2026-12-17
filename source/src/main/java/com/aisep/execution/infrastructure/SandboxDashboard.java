package com.aisep.execution.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.execution.api.ExecutionEnvironment;
import com.aisep.execution.application.ImageRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 8: the execution host and sandbox runs (FR-DSH-001, FR-EXE-*). */
@Component
class SandboxDashboard implements Dashboard.AdminIndicatorSource {

    private final JdbcClient jdbc;
    private final ExecutionEnvironment environment;
    private final ImageRegistry images;
    private final Clock clock;

    SandboxDashboard(JdbcClient jdbc, ExecutionEnvironment environment, ImageRegistry images, Clock clock) {
        this.jdbc = jdbc;
        this.environment = environment;
        this.images = images;
        this.clock = clock;
    }

    @Override
    public Indicator indicator() {
        boolean up = environment.available();
        long[] c = jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status IN ('PENDING','RUNNING')),
                               count(*) FILTER (WHERE status = 'FINISHED' AND outcome NOT IN ('EXITED','CANCELLED') AND finished_at >= :since),
                               count(*) FILTER (WHERE status = 'FINISHED' AND finished_at >= :since)
                        FROM sandbox_runs
                        """)
                .param("since", Timestamp.from(clock.instant().minus(Duration.ofHours(24))))
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)}).single();
        long active = images.list().stream().filter(i -> i.active()).count();
        Status status = !up ? Status.ALERT : c[1] > 0 ? Status.WARNING : Status.OK;
        return new Indicator("execution-host", "Execution host", status, up ? "Container engine reachable" : "Container engine unreachable",
                List.of(Metric.of("Runs active", c[0]), Metric.of("Runs finished, last 24 h", c[2]),
                        Metric.of("Runs that timed out or errored, last 24 h", c[1]), Metric.of("Active images", active)),
                "/admin/execution", 8);
    }
}
