package com.aisep.identity.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.SessionRevoker;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.identity.infrastructure.JdbcUserStore.ResetTokenRow;
import com.aisep.identity.infrastructure.JdbcUserStore.UserRow;
import com.aisep.identity.infrastructure.AccountMailer;
import com.aisep.identity.infrastructure.RateLimiter;
import com.aisep.identity.infrastructure.SecurityProperties;
import com.aisep.shared.Ids;
import com.aisep.identity.domain.PasswordPolicy;
import com.aisep.identity.infrastructure.PasswordPolicySettings;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Password change (FR-AUTH-011) and self-service reset by e-mail (FR-AUTH-012). */
@Service
public class PasswordService {

    private final JdbcUserStore store;
    private final PasswordPolicySettings policy;
    private final PasswordEncoder encoder;
    private final SessionRevoker sessions;
    private final AccountMailer mailer;
    private final RateLimiter limiter;
    private final SecurityProperties properties;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    PasswordService(JdbcUserStore store, PasswordPolicySettings policy, PasswordEncoder encoder,
            SessionRevoker sessions, AccountMailer mailer, RateLimiter limiter,
            SecurityProperties properties, AuditRecorder audit, TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.policy = policy;
        this.encoder = encoder;
        this.sessions = sessions;
        this.mailer = mailer;
        this.limiter = limiter;
        this.properties = properties;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /** Changes the password after re-checking the current one; ends every other session. */
    public void change(UUID userId, String currentPassword, String newPassword, String keepSessionId) {
        limiter.acquire("password-change:" + userId, 10, properties.rateLimitWindow());
        tx.executeWithoutResult(status -> {
            UserRow user = store.findById(userId).orElseThrow(IdentityErrors.InvalidCredentials::new);
            if (!encoder.matches(currentPassword, user.passwordHash())) {
                throw new IdentityErrors.WrongCurrentPassword();
            }
            policy.policy().check(newPassword, user.username(), user.email());
            if (encoder.matches(newPassword, user.passwordHash())) {
                throw new PasswordPolicy.PasswordRejected(java.util.List.of("Choose a password you have not just used."));
            }
            store.updatePassword(userId, encoder.encode(newPassword), false);
            audit.record(AuditEvent.byUser(userId, "PASSWORD_CHANGED", null, Map.of(), AuditEvent.Outcome.SUCCESS));
        });
        sessions.revokeAllExcept(userId, keepSessionId);
    }

    public boolean resetAvailable() {
        return mailer.available();
    }

    /**
     * Sends a reset link if an active account has this e-mail address. The caller always gets the
     * same answer, so the response does not reveal whether the account exists.
     */
    public void requestReset(String email, String clientAddress) {
        if (!mailer.available()) {
            throw new IdentityErrors.ResetUnavailable();
        }
        limiter.acquire("reset-ip:" + clientAddress, properties.loginLimitPerIp(), properties.rateLimitWindow());
        limiter.acquire("reset-account:" + email.trim().toLowerCase(java.util.Locale.ROOT),
                properties.loginLimitPerAccount(), properties.rateLimitWindow());
        record Issued(UserRow user, String token, Instant expires) {}
        Optional<Issued> issued = tx.execute(status -> store.findActiveByEmail(email.trim()).map(user -> {
            String token = Tokens.newToken();
            Instant expires = clock.instant().plus(properties.resetTokenTtl());
            store.expireOpenResetTokens(user.id());
            store.insertResetToken(Ids.newId(), user.id(), Tokens.sha256(token), expires);
            audit.record(AuditEvent.byUser(user.id(), "PASSWORD_RESET_REQUESTED", null, Map.of(), AuditEvent.Outcome.SUCCESS));
            return new Issued(user, token, expires);
        }));
        issued.ifPresent(i -> mailer.send(i.user().email(), i.user().displayName(), i.token(), i.expires()));
    }

    /** Sets a new password with a valid, unused, unexpired token; ends all sessions of the user. */
    public void reset(String token, String newPassword) {
        UUID userId = tx.execute(status -> {
            ResetTokenRow row = store.lockResetToken(Tokens.sha256(token))
                    .filter(t -> t.usedAt() == null && t.expiresAt().isAfter(clock.instant()))
                    .orElseThrow(IdentityErrors.ResetTokenInvalid::new);
            UserRow user = store.findById(row.userId())
                    .filter(u -> u.status() == UserStatus.ACTIVE)
                    .orElseThrow(IdentityErrors.ResetTokenInvalid::new);
            policy.policy().check(newPassword, user.username(), user.email());
            store.updatePassword(user.id(), encoder.encode(newPassword), false);
            store.markResetTokenUsed(row.id());
            audit.record(AuditEvent.byUser(user.id(), "PASSWORD_RESET_COMPLETED", null, Map.of(), AuditEvent.Outcome.SUCCESS));
            return user.id();
        });
        if (userId != null) {
            sessions.revokeAll(userId);
        }
    }
}
