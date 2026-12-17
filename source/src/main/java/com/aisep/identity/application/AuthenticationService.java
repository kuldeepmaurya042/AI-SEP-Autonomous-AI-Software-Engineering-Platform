package com.aisep.identity.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.AisepPrincipal;
import com.aisep.identity.api.SessionState;
import com.aisep.identity.domain.SessionStateRules;
import com.aisep.identity.domain.SessionStateRules.MfaEnforcement;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.identity.infrastructure.JdbcUserStore.UserRow;
import com.aisep.identity.infrastructure.PasswordPolicySettings;
import com.aisep.identity.infrastructure.RateLimiter;
import com.aisep.identity.infrastructure.SecurityProperties;
import com.aisep.identity.spi.IdentityProvider;
import com.aisep.identity.spi.IdentityProvider.Verification;
import com.aisep.platform.api.SettingsService;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login through the configured {@link IdentityProvider} (FR-AUTH-016) with rate limits, uniform
 * failures and auditing (FR-AUTH-009, -010), and the session state that follows (password change,
 * MFA enrolment or MFA verification).
 */
@Service
public class AuthenticationService {

    public static final String MFA_ENFORCEMENT_SETTING = "security.mfa.enforcement";

    private final JdbcUserStore store;
    private final IdentityProvider provider;
    private final RateLimiter limiter;
    private final SecurityProperties properties;
    private final PasswordPolicySettings policy;
    private final SettingsService settings;
    private final AuditRecorder audit;
    private final Clock clock;

    AuthenticationService(
            JdbcUserStore store,
            IdentityProvider provider,
            RateLimiter limiter,
            SecurityProperties properties,
            PasswordPolicySettings policy,
            SettingsService settings,
            AuditRecorder audit,
            Clock clock) {
        this.store = store;
        this.provider = provider;
        this.limiter = limiter;
        this.properties = properties;
        this.policy = policy;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
    }

    /** Verifies the credentials and returns the principal in its first session state. */
    @Transactional(noRollbackFor = IdentityErrors.InvalidCredentials.class)
    public AisepPrincipal login(String login, String password, String clientAddress) {
        String normalized = login.trim().toLowerCase(Locale.ROOT);
        limiter.acquire("login-ip:" + clientAddress, properties.loginLimitPerIp(), properties.rateLimitWindow());
        limiter.acquire("login-account:" + normalized, properties.loginLimitPerAccount(), properties.rateLimitWindow());

        switch (provider.verify(normalized, password)) {
            case Verification.Rejected rejected -> {
                Map<String, Object> extra = rejected.userId() == null
                        ? Map.of("login", truncate(normalized))
                        : Map.of();
                deny(rejected.userId(), rejected.reason().name(), extra);
                if (rejected.lockedNow() && rejected.userId() != null) {
                    audit.record(AuditEvent.bySystem(
                            "ACCOUNT_LOCKED", null,
                            Map.of("userId", rejected.userId().toString(),
                                    "until", clock.instant().plus(policy.lockDuration()).toString()),
                            AuditEvent.Outcome.SUCCESS));
                }
                throw new IdentityErrors.InvalidCredentials();
            }
            case Verification.Verified verified -> {
                UserRow user = store.findById(verified.userId()).orElseThrow(IdentityErrors.InvalidCredentials::new);
                SessionState state = nextState(user);
                audit.record(AuditEvent.byUser(
                        user.id(), "LOGIN_SUCCESS", null,
                        Map.of("state", state.name(), "provider", provider.id()), AuditEvent.Outcome.SUCCESS));
                return new AisepPrincipal(user.id(), user.username(), user.role(), state);
            }
        }
    }

    /** The state after a password change or MFA enrolment, re-read from the database. */
    @Transactional(readOnly = true)
    public SessionState nextStateFor(UUID userId) {
        return nextState(store.findById(userId).orElseThrow(IdentityErrors.InvalidCredentials::new));
    }

    @Transactional(readOnly = true)
    public MfaEnforcement mfaEnforcement() {
        String value = settings.get(MFA_ENFORCEMENT_SETTING, String.class, MfaEnforcement.NONE.name());
        try {
            return MfaEnforcement.valueOf(value);
        } catch (IllegalArgumentException e) {
            return MfaEnforcement.NONE;
        }
    }

    public void recordLogout(AisepPrincipal principal) {
        audit.record(AuditEvent.byUser(principal.userId(), "LOGOUT", null, Map.of(), AuditEvent.Outcome.SUCCESS));
    }

    private SessionState nextState(UserRow user) {
        return SessionStateRules.afterPassword(
                user.mustChangePassword(), user.mfaEnabled(), user.mfaRequired(), user.role(), mfaEnforcement());
    }

    private void deny(@Nullable UUID userId, String reason, Map<String, Object> extra) {
        Map<String, Object> target = new java.util.HashMap<>(extra);
        target.put("reason", reason);
        audit.recordIndependently(
                new AuditEvent(userId, AuditEvent.ActorType.USER, "LOGIN_FAILURE", null, target, AuditEvent.Outcome.DENIED));
    }

    private static String truncate(String value) {
        return value.length() <= 100 ? value : value.substring(0, 100);
    }
}
