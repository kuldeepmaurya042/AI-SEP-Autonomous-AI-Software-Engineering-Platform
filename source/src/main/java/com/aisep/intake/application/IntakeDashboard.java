package com.aisep.intake.application;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.audit.api.AuditQuery;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 10: document uploads and malware scanning (FR-DSH-001, FR-DOC-004/005). */
@Component
class IntakeDashboard implements Dashboard.AdminIndicatorSource {

    private final JdbcClient jdbc;
    private final IntakeService intake;
    private final AuditQuery audit;
    private final Clock clock;

    IntakeDashboard(JdbcClient jdbc, IntakeService intake, AuditQuery audit, Clock clock) {
        this.jdbc = jdbc;
        this.intake = intake;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public Indicator indicator() {
        Instant since = clock.instant().minus(Duration.ofDays(30));
        long[] c = jdbc.sql("""
                        SELECT count(*), count(*) FILTER (WHERE scan_status = 'UNSCANNED') FROM document_versions WHERE created_at >= :since
                        """)
                .param("since", Timestamp.from(since)).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
        long infected = audit.count(Set.of("DOCUMENT_INFECTED"), null, since);
        boolean scanner = intake.scannerConfigured();
        String scanning = scanner ? "ClamAV configured" : intake.unscannedAcknowledged() ? "Off (accepted by an administrator)"
                : "Off (uploads refused until accepted)";
        Status status = infected > 0 ? Status.ALERT : scanner ? Status.OK : Status.WARNING;
        return new Indicator("uploads", "Uploads (30 days)", status, infected + " quarantined",
                List.of(Metric.of("Files accepted", c[0]), Metric.of("Accepted unscanned", c[1]), new Metric("Malware scanning", scanning)),
                "/admin/security", 10);
    }
}
