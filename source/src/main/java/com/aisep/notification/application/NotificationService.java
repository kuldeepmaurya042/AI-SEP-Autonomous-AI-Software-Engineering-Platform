package com.aisep.notification.application;

import com.aisep.audit.api.AuditRecorded;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.api.UserSummary;
import com.aisep.notification.domain.NotificationRules;
import com.aisep.notification.domain.NotificationType;
import com.aisep.notification.infrastructure.JdbcNotificationStore;
import com.aisep.notification.infrastructure.JdbcNotificationStore.NotificationRow;
import com.aisep.notification.infrastructure.JdbcNotificationStore.PreferenceRow;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * In-app and e-mail notifications (FR-DSH-004, FR-DOC-005, FR-AIU-005; D-190). Each audit record
 * is matched against {@link NotificationRules} before its transaction commits, so a notification
 * exists exactly when the change that caused it does. Writing happens under a JDBC savepoint: a
 * fault here is rolled back to the savepoint, logged, and never undoes the business change. After commit, the notification is pushed
 * to the recipient's open event stream and, when SMTP is configured and the recipient opted in,
 * e-mailed on a virtual thread.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    static final Set<String> SOURCES = Set.of("CLARIFICATION_ROUND_CREATED", "APPROVAL_REQUESTED", "JOB_FINISHED",
            "CAPABILITY_GRANTED", "CAPABILITY_REVOKED", "MEMBER_ADDED", "MEMBER_REMOVED", "MEMBER_ROLE_CHANGED",
            "USER_MFA_RESET", "OPTIN_REQUESTED", "OPTIN_APPROVED", "OPTIN_REJECTED", "OPTIN_REVOKED", "DOCUMENT_INFECTED",
            "AI_BUDGET_WARNING", "AI_BUDGET_REACHED", "EXECUTION_HOST_UNAVAILABLE", "EXECUTION_HOST_AVAILABLE",
            "AI_PROVIDER_CREDENTIALS_REFUSED");
    static final int MAX_PAGE = 100;

    private final NotificationRules.Directory directory;
    private final JdbcNotificationStore store;
    private final UserAccounts users;
    private final EventHub hub;
    private final NotificationMailer mailer;
    private final TransactionTemplate standalone;
    private final DataSource dataSource;
    private final Clock clock;
    private final Duration retention;

    NotificationService(NotificationRules.Directory directory, JdbcNotificationStore store, UserAccounts users, EventHub hub,
            NotificationMailer mailer, PlatformTransactionManager tx, DataSource dataSource, Clock clock,
            @Value("${aisep.notification.retention:P180D}") Duration retention) {
        this.directory = directory;
        this.store = store;
        this.users = users;
        this.hub = hub;
        this.mailer = mailer;
        this.standalone = new TransactionTemplate(tx);
        this.dataSource = dataSource;
        this.clock = clock;
        this.retention = retention;
    }

    /** One stored notification as the API shows it. */
    public record View(UUID id, String type, String typeLabel, @Nullable UUID projectId, String title, String body, String link,
            Instant createdAt, @Nullable Instant readAt, String emailStatus) {
        static View of(NotificationRow r) {
            return new View(r.id(), r.type().name(), r.type().label(), r.projectId(), r.title(), r.body(), r.link(), r.createdAt(),
                    r.readAt(), r.emailStatus());
        }
    }

    public record Page(List<View> items, long unreadCount) {}

    public record TypeOption(String key, String label) {}

    public record Preferences(boolean emailEnabled, List<String> types, long version, boolean emailAvailable,
            List<TypeOption> availableTypes) {}

    private record Created(NotificationRow row, @Nullable UserSummary emailTo) {}

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    void on(AuditRecorded recorded) {
        if (!SOURCES.contains(recorded.event().eventType())) {
            return;
        }
        List<Created> created;
        try {
            created = TransactionSynchronizationManager.isActualTransactionActive() ? underSavepoint(recorded)
                    : standalone.execute(status -> write(recorded));
        } catch (RuntimeException | SQLException e) {
            log.error("Notifications for audit record {} ({}) could not be written", recorded.seq(),
                    recorded.event().eventType(), e);
            return;
        }
        if (created == null || created.isEmpty()) {
            return;
        }
        afterCommit(() -> deliver(created));
    }

    /**
     * Runs {@link #write} under a JDBC savepoint on the transaction's connection, so a failure rolls
     * back only the notifications and the business change still commits.
     */
    private List<Created> underSavepoint(AuditRecorded recorded) throws SQLException {
        Connection con = DataSourceUtils.getConnection(dataSource);
        try {
            // A deadlock aborts only the statement inside the savepoint; rolling back to it and writing
            // again keeps the notifications (D-239).
            for (int attempt = 1; ; attempt++) {
                Savepoint sp = con.setSavepoint();
                try {
                    List<Created> out = write(recorded);
                    con.releaseSavepoint(sp);
                    return out;
                } catch (org.springframework.dao.PessimisticLockingFailureException e) {
                    con.rollback(sp);
                    if (attempt >= 3) {
                        throw e;
                    }
                    log.warn("Notifications for audit record {} met a deadlock; writing them again", recorded.seq());
                } catch (RuntimeException e) {
                    con.rollback(sp);
                    throw e;
                }
            }
        } finally {
            DataSourceUtils.releaseConnection(con, dataSource);
        }
    }

    private List<Created> write(AuditRecorded recorded) {
        List<NotificationRules.Draft> drafts = NotificationRules.drafts(recorded.event(), directory);
        if (drafts.isEmpty()) {
            return List.of();
        }
        Map<UUID, UserSummary> recipients = users.findAll(drafts.stream().map(NotificationRules.Draft::recipient).toList());
        List<Created> out = new ArrayList<>();
        for (NotificationRules.Draft d : drafts) {
            UserSummary user = recipients.get(d.recipient());
            if (user == null || user.status() != UserStatus.ACTIVE) {
                continue;
            }
            boolean email = mailer.available() && wantsEmail(d.recipient(), d.type());
            UUID id = Ids.newId();
            String title = clip(d.title(), 200);
            String body = clip(d.body(), 2000);
            if (store.insert(id, d.recipient(), d.type(), d.projectId(), title, body, d.link(), recorded.seq(), recorded.occurredAt(),
                    email)) {
                store.find(id).ifPresent(row -> out.add(new Created(row, email ? user : null)));
            }
        }
        return out;
    }

    private boolean wantsEmail(UUID userId, NotificationType type) {
        return store.preferences(userId).map(p -> p.emailEnabled() && (p.types().isEmpty() || p.types().contains(type)))
                .orElse(false);
    }

    private void deliver(List<Created> created) {
        for (Created c : created) {
            View v = View.of(c.row());
            Map<String, Object> push = new LinkedHashMap<>();
            push.put("id", v.id().toString());
            push.put("type", v.type());
            push.put("title", v.title());
            push.put("body", v.body());
            push.put("link", v.link());
            push.put("createdAt", v.createdAt().toString());
            try {
                hub.push(c.row().userId(), push);
            } catch (RuntimeException e) {
                log.warn("Notification {} could not be pushed to open streams", v.id(), e);
            }
        }
        List<Created> mails = created.stream().filter(c -> c.emailTo() != null).toList();
        if (!mails.isEmpty()) {
            Thread.ofVirtual().name("notification-mail").start(() -> {
                for (Created c : mails) {
                    UserSummary to = c.emailTo();
                    if (to == null) {
                        continue;
                    }
                    boolean sent = mailer.send(to.email(), to.displayName(), c.row().title(), c.row().body(), c.row().link());
                    try {
                        store.emailResult(c.row().id(), sent, clock.instant());
                    } catch (RuntimeException e) {
                        log.warn("E-mail result of notification {} could not be recorded", c.row().id(), e);
                    }
                }
            });
        }
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    // Reading and preferences ---------------------------------------------------------------

    @Transactional(readOnly = true)
    public Page list(UUID userId, boolean unreadOnly, @Nullable Instant before, int limit) {
        int l = Math.max(1, Math.min(limit, MAX_PAGE));
        return new Page(store.list(userId, unreadOnly, before, l).stream().map(View::of).toList(), store.unread(userId));
    }

    @Transactional(readOnly = true)
    public long unread(UUID userId) {
        return store.unread(userId);
    }

    /** Marks one of the user's notifications read; another user's notification is reported as not found. */
    @Transactional
    public long markRead(UUID userId, UUID id) {
        NotificationRow row = store.find(id).filter(r -> r.userId().equals(userId))
                .orElseThrow(() -> new Errors.NotFound("The notification"));
        store.markRead(row.id(), userId, clock.instant());
        return store.unread(userId);
    }

    @Transactional
    public long markAllRead(UUID userId) {
        store.markAllRead(userId, clock.instant());
        return 0;
    }

    @Transactional(readOnly = true)
    public Preferences preferences(UUID userId) {
        PreferenceRow p = store.preferences(userId).orElse(new PreferenceRow(userId, false, Set.of(), 0));
        return new Preferences(p.emailEnabled(), p.types().stream().map(Enum::name).sorted().toList(), p.version(),
                mailer.available(), java.util.Arrays.stream(NotificationType.values())
                        .map(t -> new TypeOption(t.name(), t.label())).toList());
    }

    @Transactional
    public Preferences savePreferences(UUID userId, boolean emailEnabled, List<String> types, @Nullable Long expectedVersion) {
        Set<NotificationType> parsed = EnumSet.noneOf(NotificationType.class);
        for (String t : types) {
            try {
                parsed.add(NotificationType.valueOf(t));
            } catch (IllegalArgumentException e) {
                throw new Errors.BadRequest("UNKNOWN_TYPE", "Unknown notification type: " + clip(t, 60) + ".");
            }
        }
        if (!store.savePreferences(userId, emailEnabled, parsed, expectedVersion, clock.instant())) {
            throw new Errors.Conflict("STALE_VERSION", "The settings were changed elsewhere; reload and try again.");
        }
        return preferences(userId);
    }

    /** Removes notifications older than the retention period, daily. */
    @Scheduled(cron = "${aisep.notification.purge-cron:0 17 3 * * *}")
    @Transactional
    public void purge() {
        int n = store.purgeBefore(clock.instant().minus(retention));
        if (n > 0) {
            log.info("Removed {} notifications older than {}", n, retention);
        }
    }
}
