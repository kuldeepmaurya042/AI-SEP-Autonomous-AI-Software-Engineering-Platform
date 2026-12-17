package com.aisep.dashboard.spi;

import com.aisep.access.api.Operation;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Building blocks of the dashboards and the contracts modules implement (FR-DSH-001, FR-DSH-002). */
public final class Dashboard {

    private Dashboard() {}

    /** How an indicator or row should draw attention. */
    public enum Status {
        OK,
        INFO,
        WARNING,
        ALERT
    }

    /** One labelled figure. */
    public record Metric(String label, String value) {
        public static Metric of(String label, long value) {
            return new Metric(label, Long.toString(value));
        }
    }

    /** An administrator indicator: a headline, its status, supporting figures and where to act. */
    public record Indicator(String key, String title, Status status, String headline, List<Metric> metrics, @Nullable String link,
            int order) {}

    /** A line of a user panel. */
    public record Row(String label, String detail, Status status, @Nullable String link) {}

    /** A user panel: rows (at most {@link #MAX_ROWS}), the full count and text for when there is nothing to show. */
    public record Panel(String key, String title, List<Row> rows, int total, String empty, int order) {}

    public static final int MAX_ROWS = 10;

    /** Contributes one administrator indicator. */
    public interface AdminIndicatorSource {
        Indicator indicator();
    }

    /** One project the user may see in a panel. */
    public record VisibleProject(UUID id, String key, String name, String state, String role) {
        public String label() {
            return key + " " + name;
        }
    }

    /**
     * Contributes one user panel. When {@link #projectOperation()} is set, {@code projects} holds only the
     * user's projects in which the user may perform it; panels never see other projects.
     */
    public interface UserPanelSource {
        @Nullable Operation projectOperation();

        Panel panel(UUID userId, List<VisibleProject> projects);
    }

    /** Builds a panel from rows, keeping the first {@link #MAX_ROWS}. */
    public static Panel panel(String key, String title, List<Row> rows, String empty, int order) {
        return new Panel(key, title, rows.size() > MAX_ROWS ? List.copyOf(rows.subList(0, MAX_ROWS)) : List.copyOf(rows), rows.size(),
                empty, order);
    }
}
