package com.aisep.identity.infrastructure;

import com.aisep.identity.application.Tokens;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * At start-up: if no active administrator exists, issues a fresh one-time setup token, prints it
 * once to the console and writes it to {@code <storage>/bootstrap/token} (FR-USR-001). Only its
 * Argon2id hash is stored (SDD 5.1). Otherwise closes setup permanently.
 */
@Component
class BootstrapInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapInitializer.class);

    private final JdbcUserStore store;
    private final BootstrapTokenFile tokenFile;
    private final SecurityProperties properties;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PasswordEncoder encoder;

    BootstrapInitializer(JdbcUserStore store, BootstrapTokenFile tokenFile, SecurityProperties properties,
            TransactionTemplate tx, Clock clock, PasswordEncoder encoder) {
        this.store = store;
        this.tokenFile = tokenFile;
        this.properties = properties;
        this.tx = tx;
        this.clock = clock;
        this.encoder = encoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        String token = tx.execute(status -> {
            store.lockBootstrap();
            if (store.countActiveAdmins() > 0) {
                store.closeBootstrap();
                return null;
            }
            String fresh = Tokens.newToken();
            Instant expires = clock.instant().plus(properties.bootstrapTokenTtl());
            store.openBootstrap(encoder.encode(fresh), expires);
            return fresh;
        });
        if (token == null) {
            tokenFile.delete();
            return;
        }
        tokenFile.write(token);
        log.warn("No administrator exists. First-run setup token (valid {}): {} -- open /setup in a browser. "
                + "The token is also in <storage>/bootstrap/token.", properties.bootstrapTokenTtl(), token);
    }
}
