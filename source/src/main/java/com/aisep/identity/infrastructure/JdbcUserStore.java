package com.aisep.identity.infrastructure;

import com.aisep.shared.PageResult;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.api.UserSummary;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for users, MFA secrets, reset tokens and the bootstrap state. */
@Repository
public class JdbcUserStore {

    private final JdbcClient jdbc;

    JdbcUserStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Full user row, including the password hash; never leaves the identity module. */
    public record UserRow(
            UUID id,
            String username,
            String email,
            String displayName,
            Role role,
            UserStatus status,
            String passwordHash,
            boolean mustChangePassword,
            int failedLoginCount,
            @Nullable Instant lockedUntil,
            boolean adminLocked,
            boolean mfaEnabled,
            boolean mfaRequired,
            @Nullable Instant lastLoginAt,
            Instant createdAt,
            long version) {

        public boolean isLocked(Instant now) {
            return adminLocked || (lockedUntil != null && lockedUntil.isAfter(now));
        }

        public UserSummary toSummary() {
            return new UserSummary(id, username, email, displayName, role, status, mfaEnabled, mfaRequired,
                    mustChangePassword, adminLocked, lockedUntil, lastLoginAt, createdAt, version);
        }

        @Override
        public String toString() {
            return "UserRow[id=" + id + ", username=" + username + "]";
        }
    }

    public record MfaRow(
            UUID userId,
            @Nullable String secretCiphertext,
            @Nullable String pendingSecretCiphertext,
            String[] recoveryCodeHashes,
            long lastUsedStep,
            @Nullable Instant enrolledAt) {}

    public record ResetTokenRow(UUID id, UUID userId, Instant expiresAt, @Nullable Instant usedAt) {}

    public record BootstrapRow(String status, @Nullable String tokenHash, @Nullable Instant expiresAt) {}

    public void insert(UserRow u) {
        jdbc.sql(
                        """
                        INSERT INTO users (id, username, email, display_name, role, status, password_hash,
                            must_change_password, mfa_required, password_changed_at, created_at, updated_at)
                        VALUES (:id, :username, :email, :displayName, :role, :status, :hash,
                            :mustChange, :mfaRequired, now(), now(), now())
                        """)
                .param("id", u.id())
                .param("username", u.username())
                .param("email", u.email())
                .param("displayName", u.displayName())
                .param("role", u.role().name())
                .param("status", u.status().name())
                .param("hash", u.passwordHash())
                .param("mustChange", u.mustChangePassword())
                .param("mfaRequired", u.mfaRequired())
                .update();
    }

    public Optional<UserRow> findById(UUID id) {
        return jdbc.sql("SELECT * FROM users WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> map(rs))
                .optional();
    }

    /** Finds a user by username or e-mail, case-insensitively. */
    public Optional<UserRow> findByLogin(String login) {
        String key = login.toLowerCase(Locale.ROOT);
        return jdbc.sql("SELECT * FROM users WHERE lower(username) = :key OR lower(email) = :key")
                .param("key", key)
                .query((rs, n) -> map(rs))
                .optional();
    }

    public Optional<UserRow> findActiveByEmail(String email) {
        return jdbc.sql("SELECT * FROM users WHERE lower(email) = :email AND status = 'ACTIVE'")
                .param("email", email.toLowerCase(Locale.ROOT))
                .query((rs, n) -> map(rs))
                .optional();
    }

    public com.aisep.identity.api.UserAccounts.Statistics statistics() {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status = 'ACTIVE'),
                               count(*) FILTER (WHERE status = 'DISABLED'),
                               count(*) FILTER (WHERE status = 'ACTIVE' AND (admin_locked OR locked_until > now())),
                               count(*) FILTER (WHERE status = 'ACTIVE' AND role = 'ADMIN'),
                               count(*) FILTER (WHERE status = 'ACTIVE' AND NOT mfa_enabled),
                               count(*) FILTER (WHERE last_login_at > now() - interval '24 hours')
                        FROM users
                        """)
                .query((rs, n) -> new com.aisep.identity.api.UserAccounts.Statistics(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        rs.getLong(4), rs.getLong(5), rs.getLong(6)))
                .single();
    }

    public long countActiveAdmins() {
        return jdbc.sql("SELECT count(*) FROM users WHERE role = 'ADMIN' AND status = 'ACTIVE'")
                .query(Long.class)
                .single();
    }

    /**
     * Counts a failed login. When the count reaches {@code maxFailures} the account locks until
     * {@code lockUntil} and the counter restarts. Returns true if this attempt locked it.
     */
    public boolean recordFailedLogin(UUID id, int maxFailures, Instant lockUntil) {
        return jdbc.sql(
                        """
                        UPDATE users SET
                            locked_until = CASE WHEN failed_login_count + 1 >= :max THEN :lockUntil ELSE locked_until END,
                            failed_login_count = CASE WHEN failed_login_count + 1 >= :max THEN 0 ELSE failed_login_count + 1 END,
                            updated_at = now()
                        WHERE id = :id
                        RETURNING locked_until = :lockUntil
                        """)
                .param("max", maxFailures)
                .param("lockUntil", Timestamp.from(lockUntil))
                .param("id", id)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    public void recordSuccessfulLogin(UUID id, @Nullable String upgradedHash) {
        jdbc.sql(
                        """
                        UPDATE users SET failed_login_count = 0, locked_until = NULL, last_login_at = now(),
                            password_hash = COALESCE(:hash, password_hash), updated_at = now()
                        WHERE id = :id
                        """)
                .param("hash", upgradedHash)
                .param("id", id)
                .update();
    }

    public void updatePassword(UUID id, String hash, boolean mustChange) {
        jdbc.sql(
                        """
                        UPDATE users SET password_hash = :hash, must_change_password = :mustChange,
                            password_changed_at = now(), failed_login_count = 0, locked_until = NULL,
                            updated_at = now(), version = version + 1
                        WHERE id = :id
                        """)
                .param("hash", hash)
                .param("mustChange", mustChange)
                .param("id", id)
                .update();
    }

    // MFA ---------------------------------------------------------------------------------

    public Optional<MfaRow> findMfa(UUID userId) {
        return jdbc.sql("SELECT * FROM user_mfa WHERE user_id = :id")
                .param("id", userId)
                .query(
                        (rs, n) ->
                                new MfaRow(
                                        rs.getObject("user_id", UUID.class),
                                        rs.getString("secret_ciphertext"),
                                        rs.getString("pending_secret_ciphertext"),
                                        strings(rs.getArray("recovery_code_hashes")),
                                        rs.getLong("last_used_step"),
                                        instant(rs, "enrolled_at")))
                .optional();
    }

    public void savePendingSecret(UUID userId, String ciphertext) {
        jdbc.sql(
                        """
                        INSERT INTO user_mfa (user_id, pending_secret_ciphertext, updated_at)
                        VALUES (:id, :secret, now())
                        ON CONFLICT (user_id) DO UPDATE SET pending_secret_ciphertext = EXCLUDED.pending_secret_ciphertext,
                            updated_at = now()
                        """)
                .param("id", userId)
                .param("secret", ciphertext)
                .update();
    }

    public void activateMfa(UUID userId, String secretCiphertext, String[] recoveryHashes, long usedStep) {
        jdbc.sql(
                        """
                        UPDATE user_mfa SET secret_ciphertext = :secret, pending_secret_ciphertext = NULL,
                            recovery_code_hashes = :codes, last_used_step = :step, enrolled_at = now(), updated_at = now()
                        WHERE user_id = :id
                        """)
                .param("secret", secretCiphertext)
                .param("codes", recoveryHashes)
                .param("step", usedStep)
                .param("id", userId)
                .update();
        jdbc.sql("UPDATE users SET mfa_enabled = true, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("id", userId)
                .update();
    }

    /** Records a used TOTP step only if it is newer than the last one; false means replay. */
    public boolean advanceUsedStep(UUID userId, long step) {
        return jdbc.sql(
                                "UPDATE user_mfa SET last_used_step = :step, updated_at = now()"
                                        + " WHERE user_id = :id AND last_used_step < :step")
                        .param("step", step)
                        .param("id", userId)
                        .update()
                == 1;
    }

    /** Removes one recovery code hash atomically; false if it was already used. */
    public boolean consumeRecoveryCode(UUID userId, String hash) {
        return jdbc.sql(
                                "UPDATE user_mfa SET recovery_code_hashes = array_remove(recovery_code_hashes, :hash),"
                                        + " updated_at = now() WHERE user_id = :id AND :hash = ANY(recovery_code_hashes)")
                        .param("hash", hash)
                        .param("id", userId)
                        .update()
                == 1;
    }

    // Password reset ----------------------------------------------------------------------

    public void insertResetToken(UUID id, UUID userId, byte[] tokenHash, Instant expiresAt) {
        jdbc.sql(
                        "INSERT INTO password_reset_tokens (id, user_id, token_hash, expires_at, created_at)"
                                + " VALUES (:id, :user, :hash, :expires, now())")
                .param("id", id)
                .param("user", userId)
                .param("hash", tokenHash)
                .param("expires", Timestamp.from(expiresAt))
                .update();
    }

    public Optional<ResetTokenRow> lockResetToken(byte[] tokenHash) {
        return jdbc.sql("SELECT id, user_id, expires_at, used_at FROM password_reset_tokens WHERE token_hash = :hash FOR UPDATE")
                .param("hash", tokenHash)
                .query(
                        (rs, n) ->
                                new ResetTokenRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("user_id", UUID.class),
                                        rs.getTimestamp("expires_at").toInstant(),
                                        instant(rs, "used_at")))
                .optional();
    }

    public void markResetTokenUsed(UUID id) {
        jdbc.sql("UPDATE password_reset_tokens SET used_at = now() WHERE id = :id").param("id", id).update();
    }

    /** Invalidates earlier unused tokens when a new one is issued. */
    public void expireOpenResetTokens(UUID userId) {
        jdbc.sql("UPDATE password_reset_tokens SET used_at = now() WHERE user_id = :user AND used_at IS NULL")
                .param("user", userId)
                .update();
    }

    // Bootstrap ---------------------------------------------------------------------------

    public Optional<BootstrapRow> lockBootstrap() {
        return jdbc.sql("SELECT status, token_hash, expires_at FROM bootstrap_state WHERE id = 1 FOR UPDATE")
                .query((rs, n) -> new BootstrapRow(rs.getString(1), rs.getString(2), instant(rs, "expires_at")))
                .optional();
    }

    public Optional<BootstrapRow> readBootstrap() {
        return jdbc.sql("SELECT status, token_hash, expires_at FROM bootstrap_state WHERE id = 1")
                .query((rs, n) -> new BootstrapRow(rs.getString(1), rs.getString(2), instant(rs, "expires_at")))
                .optional();
    }

    public void openBootstrap(String tokenHash, Instant expiresAt) {
        jdbc.sql(
                        """
                        INSERT INTO bootstrap_state (id, status, token_hash, expires_at, updated_at)
                        VALUES (1, 'OPEN', :hash, :expires, now())
                        ON CONFLICT (id) DO UPDATE SET status = 'OPEN', token_hash = EXCLUDED.token_hash,
                            expires_at = EXCLUDED.expires_at, closed_at = NULL, updated_at = now()
                        """)
                .param("hash", tokenHash)
                .param("expires", Timestamp.from(expiresAt))
                .update();
    }

    public void closeBootstrap() {
        jdbc.sql(
                        """
                        INSERT INTO bootstrap_state (id, status, closed_at, updated_at) VALUES (1, 'CLOSED', now(), now())
                        ON CONFLICT (id) DO UPDATE SET status = 'CLOSED', token_hash = NULL, expires_at = NULL,
                            closed_at = now(), updated_at = now()
                        """)
                .update();
    }


    // Administration (M2) -----------------------------------------------------------------

    /** Search criteria for the admin user list (FR-USR-009). */
    public record UserSearch(
            @Nullable String text,
            @Nullable Role role,
            @Nullable UserStatus status,
            @Nullable Collection<UUID> restrictTo,
            @Nullable Instant lastLoginFrom,
            @Nullable Instant lastLoginTo,
            boolean neverLoggedIn,
            String sort,
            boolean descending) {}

    private static final Map<String, String> SORT_COLUMNS = Map.of(
            "username", "lower(username)",
            "displayName", "lower(display_name)",
            "email", "lower(email)",
            "lastLoginAt", "last_login_at",
            "createdAt", "created_at",
            "role", "role",
            "status", "status");

    public static boolean sortable(String field) {
        return SORT_COLUMNS.containsKey(field);
    }

    public PageResult<UserRow> search(UserSearch search, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        Map<String, Object> params = new HashMap<>();
        if (search.text() != null && !search.text().isBlank()) {
            where.append(" AND (lower(username) LIKE :text ESCAPE '\\' OR lower(email) LIKE :text ESCAPE '\\'"
                    + " OR lower(display_name) LIKE :text ESCAPE '\\')");
            params.put("text", "%" + likeEscape(search.text().trim().toLowerCase(Locale.ROOT)) + "%");
        }
        if (search.role() != null) {
            where.append(" AND role = :role");
            params.put("role", search.role().name());
        }
        if (search.status() != null) {
            where.append(" AND status = :status");
            params.put("status", search.status().name());
        }
        if (search.restrictTo() != null) {
            where.append(" AND id = ANY(:ids)");
            params.put("ids", search.restrictTo().toArray(UUID[]::new));
        }
        if (search.neverLoggedIn()) {
            where.append(" AND last_login_at IS NULL");
        }
        if (search.lastLoginFrom() != null) {
            where.append(" AND last_login_at >= :from");
            params.put("from", Timestamp.from(search.lastLoginFrom()));
        }
        if (search.lastLoginTo() != null) {
            where.append(" AND last_login_at < :to");
            params.put("to", Timestamp.from(search.lastLoginTo()));
        }
        String column = SORT_COLUMNS.getOrDefault(search.sort(), "lower(username)");
        String order = " ORDER BY " + column + (search.descending() ? " DESC NULLS LAST" : " ASC NULLS LAST") + ", id";
        long total = jdbc.sql("SELECT count(*) FROM users" + where).params(params).query(Long.class).single();
        List<UserRow> items = jdbc.sql("SELECT * FROM users" + where + order + " LIMIT :limit OFFSET :offset")
                .params(params)
                .param("limit", size)
                .param("offset", (long) page * size)
                .query((rs, n) -> map(rs))
                .list();
        return new PageResult<>(items, page, size, total);
    }

    public List<UserRow> findAll(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT * FROM users WHERE id = ANY(:ids)")
                .param("ids", ids.toArray(UUID[]::new))
                .query((rs, n) -> map(rs))
                .list();
    }

    /** Locks the row of the user for update; empty if unknown. */
    public Optional<UserRow> lockById(UUID id) {
        return jdbc.sql("SELECT * FROM users WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> map(rs))
                .optional();
    }

    /**
     * Locks the rows of all usable administrators (active, not admin-locked) and returns their IDs.
     * Holding these locks serializes concurrent changes that could remove the last one (FR-USR-011).
     */
    public List<UUID> lockUsableAdmins() {
        return jdbc.sql("SELECT id FROM users WHERE role = 'ADMIN' AND status = 'ACTIVE' AND NOT admin_locked"
                        + " ORDER BY id FOR UPDATE")
                .query(UUID.class)
                .list();
    }

    /** Applies the editable details if the version matches; returns false on a stale version. */
    public boolean updateDetails(UUID id, long expectedVersion, String email, String displayName, Role role,
            boolean mfaRequired) {
        return jdbc.sql("""
                        UPDATE users SET email = :email, display_name = :displayName, role = :role,
                            mfa_required = :mfaRequired, updated_at = now(), version = version + 1
                        WHERE id = :id AND version = :version
                        """)
                .param("email", email).param("displayName", displayName).param("role", role.name())
                .param("mfaRequired", mfaRequired).param("id", id).param("version", expectedVersion)
                .update() == 1;
    }

    public void setStatus(UUID id, UserStatus status) {
        jdbc.sql("UPDATE users SET status = :status, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("status", status.name()).param("id", id).update();
    }

    /** Admin lock (FR-USR-007); unlocking also clears a failed-login lock (FR-AUTH-008). */
    public void setAdminLocked(UUID id, boolean locked) {
        jdbc.sql("""
                        UPDATE users SET admin_locked = :locked,
                            failed_login_count = CASE WHEN :locked THEN failed_login_count ELSE 0 END,
                            locked_until = CASE WHEN :locked THEN locked_until ELSE NULL END,
                            updated_at = now(), version = version + 1
                        WHERE id = :id
                        """)
                .param("locked", locked).param("id", id).update();
    }

    /** Removes MFA enrolment: secret, pending secret and recovery codes (FR-AUTH-015). */
    public void resetMfa(UUID id) {
        jdbc.sql("DELETE FROM user_mfa WHERE user_id = :id").param("id", id).update();
        jdbc.sql("UPDATE users SET mfa_enabled = FALSE, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("id", id).update();
    }

    private static String likeEscape(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // Mapping -----------------------------------------------------------------------------

    private static UserRow map(ResultSet rs) throws SQLException {
        return new UserRow(
                rs.getObject("id", UUID.class),
                rs.getString("username"),
                rs.getString("email"),
                rs.getString("display_name"),
                Role.valueOf(rs.getString("role")),
                UserStatus.valueOf(rs.getString("status")),
                rs.getString("password_hash"),
                rs.getBoolean("must_change_password"),
                rs.getInt("failed_login_count"),
                instant(rs, "locked_until"),
                rs.getBoolean("admin_locked"),
                rs.getBoolean("mfa_enabled"),
                rs.getBoolean("mfa_required"),
                instant(rs, "last_login_at"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getLong("version"));
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static String[] strings(@Nullable Array array) throws SQLException {
        return array == null ? new String[0] : (String[]) array.getArray();
    }
}
