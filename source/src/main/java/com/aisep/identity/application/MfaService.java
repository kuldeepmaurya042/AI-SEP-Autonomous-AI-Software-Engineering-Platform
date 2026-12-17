package com.aisep.identity.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.domain.Base32;
import com.aisep.identity.domain.Totp;
import com.aisep.identity.infrastructure.JdbcUserStore;
import com.aisep.identity.infrastructure.JdbcUserStore.MfaRow;
import com.aisep.identity.infrastructure.JdbcUserStore.UserRow;
import com.aisep.identity.infrastructure.RateLimiter;
import com.aisep.identity.infrastructure.SecurityProperties;
import com.aisep.platform.api.CredentialCipher;
import com.aisep.shared.Errors;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** TOTP enrolment, verification and recovery codes (FR-AUTH-013). Secrets are encrypted at rest. */
@Service
public class MfaService {

    public record Enrolment(String secret, String otpauthUri) {}

    private static final int RECOVERY_CODES = 10;
    private static final char[] CODE_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789".toCharArray();

    private final JdbcUserStore store;
    private final CredentialCipher cipher;
    private final Totp totp;
    private final PasswordEncoder encoder;
    private final RateLimiter limiter;
    private final SecurityProperties properties;
    private final AuditRecorder audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    MfaService(JdbcUserStore store, CredentialCipher cipher, Totp totp, PasswordEncoder encoder,
            RateLimiter limiter, SecurityProperties properties, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.totp = totp;
        this.encoder = encoder;
        this.limiter = limiter;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    /** Creates a new secret, stored as pending until the user confirms a code from it. */
    @Transactional
    public Enrolment startEnrolment(UUID userId) {
        UserRow user = store.findById(userId).orElseThrow(() -> new Errors.NotFound("User"));
        if (user.mfaEnabled()) {
            throw new Errors.Conflict("MFA_ALREADY_ENABLED", "Two-step verification is already enabled.");
        }
        byte[] secret = Tokens.randomBytes(20);
        store.savePendingSecret(userId, cipher.encrypt(Base64.getEncoder().encodeToString(secret), context(userId)));
        String encoded = Base32.encode(secret);
        String label = enc(properties.mfaIssuer() + ":" + user.username());
        String uri = "otpauth://totp/" + label + "?secret=" + encoded + "&issuer=" + enc(properties.mfaIssuer())
                + "&algorithm=SHA1&digits=6&period=30";
        return new Enrolment(encoded, uri);
    }

    /** Activates MFA if the code matches the pending secret; returns recovery codes, shown once. */
    @Transactional
    public List<String> confirmEnrolment(UUID userId, String code) {
        limiter.acquire("mfa:" + userId, 10, Duration.ofMinutes(1));
        MfaRow mfa = store.findMfa(userId)
                .filter(m -> m.pendingSecretCiphertext() != null)
                .orElseThrow(() -> new Errors.Conflict("MFA_NOT_STARTED", "Start enrolment first."));
        byte[] secret = Base64.getDecoder().decode(cipher.decrypt(mfa.pendingSecretCiphertext(), context(userId)));
        OptionalLong step = totp.verify(secret, code, clock.instant(), 0);
        if (step.isEmpty()) {
            failure(userId, "ENROLMENT_CODE");
            throw new IdentityErrors.InvalidMfaCode();
        }
        List<String> codes = new ArrayList<>();
        String[] hashes = new String[RECOVERY_CODES];
        for (int i = 0; i < RECOVERY_CODES; i++) {
            String recovery = recoveryCode();
            codes.add(recovery);
            hashes[i] = encoder.encode(recovery);
        }
        store.activateMfa(userId, mfa.pendingSecretCiphertext(), hashes, step.getAsLong());
        audit.record(AuditEvent.byUser(userId, "MFA_ENROLLED", null, Map.of(), AuditEvent.Outcome.SUCCESS));
        return codes;
    }

    /** Verifies a TOTP code (never the same step twice) or a single-use recovery code. */
    @Transactional(noRollbackFor = IdentityErrors.InvalidMfaCode.class)
    public void verify(UUID userId, String code) {
        limiter.acquire("mfa:" + userId, 10, Duration.ofMinutes(1));
        MfaRow mfa = store.findMfa(userId)
                .filter(m -> m.secretCiphertext() != null)
                .orElseThrow(IdentityErrors.InvalidMfaCode::new);
        String trimmed = code.trim().toLowerCase(java.util.Locale.ROOT);
        if (trimmed.matches("[a-z0-9]{5}-[a-z0-9]{5}")) {
            for (String hash : mfa.recoveryCodeHashes()) {
                if (encoder.matches(trimmed, hash) && store.consumeRecoveryCode(userId, hash)) {
                    audit.record(AuditEvent.byUser(userId, "MFA_RECOVERY_CODE_USED", null,
                            Map.of("remaining", mfa.recoveryCodeHashes().length - 1), AuditEvent.Outcome.SUCCESS));
                    return;
                }
            }
            failure(userId, "RECOVERY_CODE");
            throw new IdentityErrors.InvalidMfaCode();
        }
        byte[] secret = Base64.getDecoder().decode(cipher.decrypt(mfa.secretCiphertext(), context(userId)));
        OptionalLong step = totp.verify(secret, trimmed, clock.instant(), mfa.lastUsedStep());
        if (step.isEmpty() || !store.advanceUsedStep(userId, step.getAsLong())) {
            failure(userId, "TOTP_CODE");
            throw new IdentityErrors.InvalidMfaCode();
        }
    }

    private void failure(UUID userId, String kind) {
        audit.recordIndependently(new AuditEvent(userId, AuditEvent.ActorType.USER, "MFA_VERIFY_FAILURE", null,
                Map.of("kind", kind), AuditEvent.Outcome.DENIED));
    }

    private String recoveryCode() {
        StringBuilder code = new StringBuilder(11);
        for (int i = 0; i < 10; i++) {
            if (i == 5) {
                code.append('-');
            }
            code.append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]);
        }
        return code.toString();
    }

    static String context(UUID userId) {
        return "user_mfa:" + userId;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
