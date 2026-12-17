package com.aisep.orchestration.application;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.access.api.Operation;
import com.aisep.orchestration.api.ExecutionStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** User panel 5: where execution of each of the user's projects stands (FR-DSH-002, FR-ORC-*). */
@Component
class ExecutionProgressDashboard implements Dashboard.UserPanelSource {

    private final ExecutionStatus executions;

    ExecutionProgressDashboard(ExecutionStatus executions) {
        this.executions = executions;
    }

    @Override
    public Operation projectOperation() {
        return Operation.PLAN_READ;
    }

    private static String words(String s) {
        return s.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    @Override
    public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
        List<Row> rows = new ArrayList<>();
        for (VisibleProject p : projects) {
            ExecutionStatus.Status s = executions.status(p.id());
            if ("NOT_STARTED".equals(s.state())) {
                continue;
            }
            long complete = s.stages().values().stream().filter(v -> "COMPLETE".equals(v) || "NOT_PERFORMED".equals(v)).count();
            String current = s.stages().entrySet().stream().filter(e -> "IN_PROGRESS".equals(e.getValue())).map(Map.Entry::getKey)
                    .map(ExecutionProgressDashboard::words).findFirst().orElse("");
            Status status = switch (s.state()) {
                case "PAUSED" -> Status.WARNING;
                case "COMPLETED" -> Status.OK;
                default -> Status.INFO;
            };
            rows.add(new Row(p.label(), words(s.state()) + " · " + complete + " of " + s.stages().size() + " stages done"
                    + (current.isEmpty() ? "" : " · now: " + current), status, "/projects/" + p.id() + "/development"));
        }
        return Dashboard.panel("execution-progress", "Execution progress", rows, "No execution has started in your projects.", 5);
    }
}
