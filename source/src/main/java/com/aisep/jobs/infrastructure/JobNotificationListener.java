package com.aisep.jobs.infrastructure;

import com.aisep.jobs.api.ConcurrencyClass;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Listens on PostgreSQL {@code LISTEN/NOTIFY} so new jobs start and cancellations take effect
 * immediately instead of at the next poll (NFR-PERF-04, FR-AI-013). Polling remains as a fallback.
 */
@Component
class JobNotificationListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JobNotificationListener.class);
    static final String QUEUE_CHANNEL = "aisep_jobs";
    static final String CANCEL_CHANNEL = "aisep_job_cancel";

    private final DataSource dataSource;
    private final JobWorkerPool pool;
    private final JobsProperties properties;
    private volatile boolean active;
    private volatile Connection current;

    JobNotificationListener(DataSource dataSource, JobWorkerPool pool, JobsProperties properties) {
        this.dataSource = dataSource;
        this.pool = pool;
        this.properties = properties;
    }

    @Override
    public void start() {
        if (!properties.workersEnabled() || active) {
            return;
        }
        active = true;
        Thread.ofVirtual().name("aisep-jobs-listener").start(this::listenLoop);
    }

    @Override
    public void stop() {
        active = false;
        Connection connection = current;
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                log.debug("Closing the listener connection failed", e);
            }
        }
    }

    @Override
    public boolean isRunning() {
        return active;
    }

    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE + 1;
    }

    private void listenLoop() {
        while (active) {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement()) {
                current = connection;
                statement.execute("LISTEN " + QUEUE_CHANNEL);
                statement.execute("LISTEN " + CANCEL_CHANNEL);
                PGConnection pg = connection.unwrap(PGConnection.class);
                while (active) {
                    PGNotification[] notifications = pg.getNotifications(5000);
                    if (notifications != null) {
                        for (PGNotification notification : notifications) {
                            dispatch(notification);
                        }
                    }
                }
            } catch (SQLException | RuntimeException e) {
                current = null;
                if (active) {
                    log.warn("Job notification listener lost its connection; reconnecting", e);
                    sleep(2000);
                }
            }
        }
    }

    private void dispatch(PGNotification notification) {
        try {
            if (QUEUE_CHANNEL.equals(notification.getName())) {
                pool.signal(ConcurrencyClass.valueOf(notification.getParameter()));
            } else if (CANCEL_CHANNEL.equals(notification.getName())) {
                pool.cancelRunning(UUID.fromString(notification.getParameter()));
            }
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring malformed notification on {}", notification.getName());
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
