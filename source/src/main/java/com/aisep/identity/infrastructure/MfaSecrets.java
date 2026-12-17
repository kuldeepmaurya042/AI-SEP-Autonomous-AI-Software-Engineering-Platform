package com.aisep.identity.infrastructure;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.spi.EncryptedValues;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** TOTP secrets of two-step verification, for key rotation (SEC-22). Context {@code user_mfa:<user id>}. */
@Component
class MfaSecrets implements EncryptedValues {

    private final JdbcClient jdbc;

    MfaSecrets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private record Row(UUID userId, @Nullable String secret, @Nullable String pending) {}

    private List<Row> rows() {
        return jdbc.sql("SELECT user_id, secret_ciphertext, pending_secret_ciphertext FROM user_mfa")
                .query((rs, i) -> new Row(rs.getObject("user_id", UUID.class), rs.getString("secret_ciphertext"),
                        rs.getString("pending_secret_ciphertext"))).list();
    }

    @Override
    public String name() {
        return "user_mfa (two-step verification secrets)";
    }

    @Override
    public Count count(CredentialCipher cipher) {
        int total = 0;
        int old = 0;
        for (Row r : rows()) {
            for (String v : new String[] {r.secret(), r.pending()}) {
                if (v != null) {
                    total++;
                    old += cipher.isCurrentKey(v) ? 0 : 1;
                }
            }
        }
        return new Count(total, old);
    }

    @Override
    @Transactional
    public int reencrypt(CredentialCipher cipher) {
        int changed = 0;
        for (Row r : rows()) {
            String context = "user_mfa:" + r.userId();
            changed += rewrite(cipher, "secret_ciphertext", r.userId(), r.secret(), context);
            changed += rewrite(cipher, "pending_secret_ciphertext", r.userId(), r.pending(), context);
        }
        return changed;
    }

    private int rewrite(CredentialCipher cipher, String column, UUID userId, @Nullable String sealed, String context) {
        if (sealed == null || cipher.isCurrentKey(sealed)) {
            return 0;
        }
        return jdbc.sql("UPDATE user_mfa SET " + column + " = :n WHERE user_id = :u AND " + column + " = :o")
                .param("n", cipher.reencrypt(sealed, context)).param("u", userId).param("o", sealed).update();
    }
}
