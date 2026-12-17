package com.aisep.notification.infrastructure;

import com.aisep.notification.domain.NotificationType;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code notifications} and {@code notification_preferences} (M17). */
@Repository
public class JdbcNotificationStore {

    public record NotificationRow(UUID id, UUID userId, NotificationType type, @Nullable UUID projectId, String title,
            String body, String link, long auditSeq, Instant createdAt, @Nullable Instant readAt, String emailStatus) {}

    public record PreferenceRow(UUID userId, boolean emailEnabled, Set<NotificationType> types, long version) {}

    private final JdbcClient jdbc;

    JdbcNotificationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static NotificationRow row(ResultSet rs, int n) throws SQLException {
        Timestamp read = rs.getTimestamp("read_at");
        return new NotificationRow(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                NotificationType.valueOf(rs.getString("type")), rs.getObject("project_id", UUID.class), rs.getString("title"),
                rs.getString("body"), rs.getString("link"), rs.getLong("audit_seq"), rs.getTimestamp("created_at").toInstant(),
                read == null ? null : read.toInstant(), rs.getString("email_status"));
    }

    /** Inserts unless the same audit record already notified this user of this type; true when inserted. */
    public boolean insert(UUID id, UUID userId, NotificationType type, @Nullable UUID projectId, String title, String body,
            String link, long auditSeq, Instant createdAt, boolean email) {
        return jdbc.sql("""
                        INSERT INTO notifications (id, user_id, type, project_id, title, body, link, audit_seq, created_at, email_status)
                        VALUES (:id, :u, :t, :p, :title, :body, :link, :seq, :at, :email)
                        ON CONFLICT (audit_seq, user_id, type) DO NOTHING
                        """)
                .param("id", id).param("u", userId).param("t", type.name()).param("p", projectId).param("title", title)
                .param("body", body).param("link", link).param("seq", auditSeq).param("at", ts(createdAt))
                .param("email", email ? "PENDING" : "NOT_REQUESTED").update() == 1;
    }

    public List<NotificationRow> list(UUID userId, boolean unreadOnly, @Nullable Instant before, int limit) {
        return jdbc.sql("SELECT * FROM notifications WHERE user_id = :u"
                        + (unreadOnly ? " AND read_at IS NULL" : "")
                        + (before == null ? "" : " AND created_at < :before")
                        + " ORDER BY created_at DESC, id LIMIT :l")
                .param("u", userId).param("before", before == null ? null : ts(before)).param("l", limit)
                .query(JdbcNotificationStore::row).list();
    }

    public Optional<NotificationRow> find(UUID id) {
        return jdbc.sql("SELECT * FROM notifications WHERE id = :id").param("id", id).query(JdbcNotificationStore::row).optional();
    }

    public long unread(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM notifications WHERE user_id = :u AND read_at IS NULL").param("u", userId)
                .query(Long.class).single();
    }

    public boolean markRead(UUID id, UUID userId, Instant at) {
        return jdbc.sql("UPDATE notifications SET read_at = :at WHERE id = :id AND user_id = :u AND read_at IS NULL")
                .param("at", ts(at)).param("id", id).param("u", userId).update() == 1;
    }

    public int markAllRead(UUID userId, Instant at) {
        return jdbc.sql("UPDATE notifications SET read_at = :at WHERE user_id = :u AND read_at IS NULL")
                .param("at", ts(at)).param("u", userId).update();
    }

    public void emailResult(UUID id, boolean sent, Instant at) {
        jdbc.sql("UPDATE notifications SET email_status = :s, email_at = :at WHERE id = :id")
                .param("s", sent ? "SENT" : "FAILED").param("at", ts(at)).param("id", id).update();
    }

    public int purgeBefore(Instant cutoff) {
        return jdbc.sql("DELETE FROM notifications WHERE created_at < :c").param("c", ts(cutoff)).update();
    }

    public Optional<PreferenceRow> preferences(UUID userId) {
        return jdbc.sql("SELECT user_id, email_enabled, types, version FROM notification_preferences WHERE user_id = :u")
                .param("u", userId)
                .query((rs, n) -> new PreferenceRow(rs.getObject(1, UUID.class), rs.getBoolean(2), types(rs.getArray(3)),
                        rs.getLong(4)))
                .optional();
    }

    private static Set<NotificationType> types(Array a) throws SQLException {
        String[] names = (String[]) a.getArray();
        return Arrays.stream(names).filter(t -> Arrays.stream(NotificationType.values()).anyMatch(v -> v.name().equals(t)))
                .map(NotificationType::valueOf).collect(Collectors.toCollection(() -> java.util.EnumSet.noneOf(NotificationType.class)));
    }

    /** Saves the preferences; false when {@code expectedVersion} is given and no longer current. */
    public boolean savePreferences(UUID userId, boolean emailEnabled, Set<NotificationType> types, @Nullable Long expectedVersion,
            Instant at) {
        String array = types.stream().map(Enum::name).sorted().collect(Collectors.joining(",", "{", "}"));
        return jdbc.sql("""
                        INSERT INTO notification_preferences (user_id, email_enabled, types, updated_at, version)
                        VALUES (:u, :e, CAST(:t AS text[]), :at, 1)
                        ON CONFLICT (user_id) DO UPDATE SET email_enabled = EXCLUDED.email_enabled, types = EXCLUDED.types,
                            updated_at = EXCLUDED.updated_at, version = notification_preferences.version + 1
                        WHERE CAST(:v AS bigint) IS NULL OR notification_preferences.version = CAST(:v AS bigint)
                        """)
                .param("u", userId).param("e", emailEnabled).param("t", array).param("at", ts(at)).param("v", expectedVersion)
                .update() == 1;
    }
}
