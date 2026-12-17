package com.aisep.requirements.infrastructure;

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

/** User panel 2: clarification questions awaiting the user's answer (FR-DSH-002). */
@Component
class ClarificationDashboard implements Dashboard.UserPanelSource {

    private final JdbcClient jdbc;

    ClarificationDashboard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Operation projectOperation() {
        return Operation.CLARIFICATION_ANSWER;
    }

    @Override
    public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
        List<Row> rows = List.of();
        if (!projects.isEmpty()) {
            Map<UUID, VisibleProject> byId = projects.stream().collect(Collectors.toMap(VisibleProject::id, Function.identity()));
            rows = jdbc.sql("""
                            SELECT project_id, count(*), count(*) FILTER (WHERE priority = 'MANDATORY')
                            FROM clarification_questions WHERE status = 'OPEN' AND project_id IN (:p)
                            GROUP BY project_id ORDER BY count(*) FILTER (WHERE priority = 'MANDATORY') DESC, count(*) DESC
                            """)
                    .param("p", byId.keySet())
                    .query((rs, n) -> {
                        UUID p = rs.getObject(1, UUID.class);
                        long open = rs.getLong(2);
                        long mandatory = rs.getLong(3);
                        return new Row(byId.get(p).label(), open + " open question" + (open == 1 ? "" : "s") + ", " + mandatory
                                + " mandatory", mandatory > 0 ? Status.WARNING : Status.INFO, "/projects/" + p + "/clarifications");
                    }).list();
        }
        return Dashboard.panel("awaiting-answer", "Awaiting my answer", rows, "No questions await your answer.", 2);
    }
}
