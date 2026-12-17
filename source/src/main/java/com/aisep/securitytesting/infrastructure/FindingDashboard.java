package com.aisep.securitytesting.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.access.api.Operation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** User panel 8: open security findings in the user's projects (FR-DSH-002). */
@Component
class FindingDashboard implements Dashboard.UserPanelSource {

    static final String OPEN = "('NEW','ASSIGNED','IN_PROGRESS','FIXED','RETEST','REOPENED')";
    private final JdbcClient jdbc;

    FindingDashboard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Operation projectOperation() {
        return Operation.SECURITY_READ;
    }

    @Override
    public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
        List<Row> rows = List.of();
        if (!projects.isEmpty()) {
            Map<UUID, VisibleProject> byId = projects.stream().collect(Collectors.toMap(VisibleProject::id, Function.identity()));
            rows = jdbc.sql("SELECT project_id, count(*), count(*) FILTER (WHERE severity IN ('CRITICAL','HIGH'))"
                            + " FROM security_findings WHERE status IN " + OPEN + " AND project_id IN (:p) GROUP BY project_id"
                            + " ORDER BY 3 DESC, 2 DESC")
                    .param("p", byId.keySet())
                    .query((rs, n) -> {
                        UUID p = rs.getObject(1, UUID.class);
                        long high = rs.getLong(3);
                        return new Row(byId.get(p).label(), rs.getLong(2) + " open, " + high + " critical or high",
                                high > 0 ? Status.ALERT : Status.WARNING, "/projects/" + p + "/security");
                    }).list();
        }
        return Dashboard.panel("security-findings", "Security findings", rows, "No open security findings in your projects.", 8);
    }
}
