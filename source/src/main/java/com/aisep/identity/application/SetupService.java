package com.aisep.identity.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.NewUser;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.infrastructure.BootstrapTokenFile;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.identity.infrastructure.JdbcUserStore.BootstrapRow;
import com.aisep.identity.infrastructure.RateLimiter;
import com.aisep.identity.infrastructure.SecurityProperties;
import java.time.Clock;
import java.util.Map;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * First-run setup (FR-USR-001..003): with a valid one-time token and no active administrator,
 * creates the first administrator, who must enrol in MFA at first sign-in. Then closes for good.
 */
@Service
public class SetupService {

    private final JdbcUserStore store;
    private final UserAccountService accounts;
    private final BootstrapTokenFile tokenFile;
    private final RateLimiter limiter;
    private final SecurityProperties properties;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PasswordEncoder encoder;

    SetupService(JdbcUserStore store, UserAccountService accounts, BootstrapTokenFile tokenFile,
            RateLimiter limiter, SecurityProperties properties, AuditRecorder audit,
            TransactionTemplate tx, Clock clock, PasswordEncoder encoder) {
        this.store = store;
        this.accounts = accounts;
        this.tokenFile = tokenFile;
        this.limiter = limiter;
        this.properties = properties;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        this.encoder = encoder;
    }

    public boolean setupRequired() {
        return store.countActiveAdmins() == 0
                && store.readBootstrap().map(b -> "OPEN".equals(b.status())).orElse(false);
    }

    public UserSummary complete(String token, String username, String email, String displayName,
            String password, String clientAddress) {
        limiter.acquire("setup-ip:" + clientAddress, 10, properties.rateLimitWindow());
        UserSummary admin = tx.execute(status -> {
            BootstrapRow state = store.lockBootstrap().orElseThrow(IdentityErrors.SetupClosed::new);
            if (!"OPEN".equals(state.status()) || store.countActiveAdmins() > 0) {
                throw new IdentityErrors.SetupClosed();
            }
            if (state.tokenHash() == null || state.expiresAt() == null
                    || !state.expiresAt().isAfter(clock.instant())
                    || !encoder.matches(token, state.tokenHash())) {
                audit.recordIndependently(AuditEvent.bySystem("BOOTSTRAP_TOKEN_REJECTED", null,
                        Map.of("client", clientAddress), AuditEvent.Outcome.DENIED));
                throw new IdentityErrors.SetupTokenInvalid();
            }
            UserSummary created = accounts.create(new NewUser(username, email, displayName, Role.ADMIN, password, false, true));
            store.closeBootstrap();
            audit.record(AuditEvent.byUser(created.id(), "BOOTSTRAP_COMPLETED", null,
                    Map.of("username", created.username()), AuditEvent.Outcome.SUCCESS));
            return created;
        });
        tokenFile.delete();
        return admin;
    }
}
