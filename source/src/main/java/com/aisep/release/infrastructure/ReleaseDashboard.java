package com.aisep.release.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.access.api.Operation;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** User panel 9: release readiness of the user's projects, from the stored criteria (FR-DSH-002, FR-RLS-002). */
@Component
class ReleaseDashboard implements Dashboard.UserPanelSource {

    private final JdbcReleaseStore store;

    ReleaseDashboard(JdbcReleaseStore store) {
        this.store = store;
    }

    @Override
    public Operation projectOperation() {
        return Operation.RELEASE_READ;
    }

    @Override
    public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
        List<Row> rows = new ArrayList<>();
        for (VisibleProject p : projects) {
            List<JdbcReleaseStore.CriterionRow> criteria = store.criteria(p.id());
            if ("RELEASED".equals(p.state())) {
                rows.add(new Row(p.label(), "Released", Status.OK, "/projects/" + p.id() + "/release"));
            } else if ("READY_FOR_RELEASE".equals(p.state())) {
                rows.add(new Row(p.label(), "Ready for release: awaiting the final release approval", Status.WARNING,
                        "/projects/" + p.id() + "/release"));
            } else if (!criteria.isEmpty()) {
                long met = criteria.stream().filter(JdbcReleaseStore.CriterionRow::met).count();
                rows.add(new Row(p.label(), met + " of " + criteria.size() + " release criteria met", Status.INFO,
                        "/projects/" + p.id() + "/release"));
            }
        }
        return Dashboard.panel("release-readiness", "Release readiness", rows, "No project has been evaluated for release yet.", 9);
    }
}
