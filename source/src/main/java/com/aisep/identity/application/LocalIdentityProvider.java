package com.aisep.identity.application;

import com.aisep.identity.api.UserStatus;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.identity.infrastructure.JdbcUserStore.UserRow;
import com.aisep.identity.infrastructure.PasswordPolicySettings;
import com.aisep.identity.spi.IdentityProvider;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Username/e-mail plus password against the local user table, with account lockout
 * (FR-AUTH-001, -006, -008) and transparent re-hashing when the encoder's defaults change.
 */
@Component
class LocalIdentityProvider implements IdentityProvider {

    private final JdbcUserStore store;
    private final PasswordEncoder encoder;
    private final PasswordPolicySettings policy;
    private final Clock clock;
    private volatile @Nullable String dummyHash;

    LocalIdentityProvider(JdbcUserStore store, PasswordEncoder encoder, PasswordPolicySettings policy, Clock clock) {
        this.store = store;
        this.encoder = encoder;
        this.policy = policy;
        this.clock = clock;
    }

    @Override
    public String id() {
        return "local";
    }

    @Override
    public Verification verify(String login, String secret) {
        Optional<UserRow> found = login.isEmpty() ? Optional.empty() : store.findByLogin(login);
        if (found.isEmpty()) {
            encoder.matches(secret, dummyHash()); // same cost as a real check
            return new Verification.Rejected(Reason.UNKNOWN_ACCOUNT, null, false);
        }
        UserRow user = found.get();
        Instant now = clock.instant();
        boolean passwordOk = encoder.matches(secret, user.passwordHash());
        if (user.status() != UserStatus.ACTIVE) {
            return new Verification.Rejected(Reason.ACCOUNT_DISABLED, user.id(), false);
        }
        if (user.isLocked(now)) {
            return new Verification.Rejected(Reason.ACCOUNT_LOCKED, user.id(), false);
        }
        if (!passwordOk) {
            boolean locked =
                    store.recordFailedLogin(user.id(), policy.maxFailedLogins(), now.plus(policy.lockDuration()));
            return new Verification.Rejected(Reason.WRONG_PASSWORD, user.id(), locked);
        }
        String upgraded = encoder.upgradeEncoding(user.passwordHash()) ? encoder.encode(secret) : null;
        store.recordSuccessfulLogin(user.id(), upgraded);
        return new Verification.Verified(user.id());
    }

    private String dummyHash() {
        String hash = dummyHash;
        if (hash == null) {
            hash = encoder.encode(Tokens.newToken());
            dummyHash = hash;
        }
        return hash;
    }
}
