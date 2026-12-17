package com.aisep.dashboard.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.Operation;
import com.aisep.access.api.ProjectRole;
import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Panel;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.project.api.ProjectDirectory;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Assembles the administrator dashboard (12 indicators, FR-DSH-001) and the user dashboard (10
 * panels, FR-DSH-002). A panel receives only the user's own memberships in which the user may
 * perform the panel's read operation, so it cannot show anything else. One failing contribution
 * shows as that indicator or panel failing, not the whole page.
 */
@Service
public class DashboardService {

    private static final Logger log = LoggerFactory.getLogger(DashboardService.class);

    private final ObjectProvider<Dashboard.AdminIndicatorSource> indicators;
    private final ObjectProvider<Dashboard.UserPanelSource> panels;
    private final ProjectDirectory projects;
    private final AccessDecisions decisions;
    private final Clock clock;

    DashboardService(ObjectProvider<Dashboard.AdminIndicatorSource> indicators, ObjectProvider<Dashboard.UserPanelSource> panels,
            ProjectDirectory projects, AccessDecisions decisions, Clock clock) {
        this.indicators = indicators;
        this.panels = panels;
        this.projects = projects;
        this.decisions = decisions;
        this.clock = clock;
    }

    public record AdminDashboard(Instant generatedAt, List<Indicator> indicators) {}

    public record UserDashboard(Instant generatedAt, List<Panel> panels) {}

    public AdminDashboard admin() {
        List<Indicator> out = new ArrayList<>();
        for (Dashboard.AdminIndicatorSource source : indicators.orderedStream().toList()) {
            try {
                out.add(source.indicator());
            } catch (RuntimeException e) {
                log.warn("Dashboard indicator {} failed", source.getClass().getSimpleName(), e);
                out.add(new Indicator(source.getClass().getSimpleName(), "Indicator unavailable", Dashboard.Status.ALERT,
                        "Could not be read", List.of(), null, 999));
            }
        }
        out.sort(Comparator.comparingInt(Indicator::order));
        return new AdminDashboard(clock.instant(), out);
    }

    public UserDashboard user(UUID userId) {
        List<VisibleProject> mine = new ArrayList<>();
        for (Map.Entry<UUID, ProjectRole> m : projects.membershipsOf(userId).entrySet()) {
            projects.find(m.getKey()).ifPresent(p -> mine.add(new VisibleProject(p.id(), p.key(), p.name(), p.state().name(),
                    m.getValue().name())));
        }
        List<Panel> out = new ArrayList<>();
        List<Dashboard.UserPanelSource> sources = panels.orderedStream().toList();
        // One access check per project for all panel operations (the account, membership, state and
        // opt-ins are read once per project instead of once per panel).
        java.util.Set<Operation> panelOps = java.util.EnumSet.noneOf(Operation.class);
        sources.stream().map(Dashboard.UserPanelSource::projectOperation).filter(java.util.Objects::nonNull).forEach(panelOps::add);
        Map<UUID, java.util.Set<Operation>> permitted = new java.util.HashMap<>();
        if (!panelOps.isEmpty()) {
            for (VisibleProject p : mine) {
                permitted.put(p.id(), decisions.allowedOperations(userId, p.id(), panelOps));
            }
        }
        for (Dashboard.UserPanelSource source : sources) {
            Operation op = source.projectOperation();
            List<VisibleProject> allowed = op == null ? List.of()
                    : mine.stream().filter(p -> permitted.getOrDefault(p.id(), java.util.Set.of()).contains(op)).toList();
            try {
                out.add(source.panel(userId, allowed));
            } catch (RuntimeException e) {
                log.warn("Dashboard panel {} failed", source.getClass().getSimpleName(), e);
                out.add(Dashboard.panel(source.getClass().getSimpleName(), "Panel unavailable",
                        List.of(new Dashboard.Row("This panel could not be loaded.", "", Dashboard.Status.ALERT, null)), "", 999));
            }
        }
        out.sort(Comparator.comparingInt(Panel::order));
        return new UserDashboard(clock.instant(), out);
    }
}
