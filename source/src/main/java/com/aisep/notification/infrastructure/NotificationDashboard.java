package com.aisep.notification.infrastructure;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.platform.api.MailService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Admin indicator 12: notifications and e-mail delivery (FR-DSH-001, FR-DSH-004). */
@Component
class NotificationDashboard implements Dashboard.AdminIndicatorSource {

    private final JdbcClient jdbc;
    private final MailService mail;
    private final Clock clock;

    NotificationDashboard(JdbcClient jdbc, MailService mail, Clock clock) {
        this.jdbc = jdbc;
        this.mail = mail;
        this.clock = clock;
    }

    @Override
    public Indicator indicator() {
        long[] c = jdbc.sql("""
                        SELECT count(*), count(*) FILTER (WHERE email_status = 'SENT'), count(*) FILTER (WHERE email_status = 'FAILED'),
                               count(*) FILTER (WHERE read_at IS NULL)
                        FROM notifications WHERE created_at >= :since
                        """)
                .param("since", Timestamp.from(clock.instant().minus(Duration.ofHours(24))))
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)}).single();
        boolean smtp = mail.available();
        Status status = c[2] > 0 ? Status.WARNING : Status.OK;
        return new Indicator("notifications", "Notifications (24 h)", status, c[0] + " sent in-app",
                List.of(new Metric("SMTP", smtp ? "Configured" : "Not configured (in-app only)"), Metric.of("E-mails sent", c[1]),
                        Metric.of("E-mails failed", c[2]), Metric.of("Still unread", c[3])),
                null, 12);
    }
}
