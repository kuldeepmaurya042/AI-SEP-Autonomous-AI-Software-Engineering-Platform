package com.aisep.securitytesting.infrastructure;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.spi.EncryptedValues;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Secrets of security testing, for key rotation (SEC-22): the SonarQube token (setting
 * {@code security.sonarqube}) and the authentication header values of scan targets in security scopes
 * (context {@code security_scopes:<scope id>}).
 */
@Component
class SecuritySecrets implements EncryptedValues {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    SecuritySecrets(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public String name() {
        return "security testing (SonarQube token, scan target credentials)";
    }

    private record Scope(UUID id, String targets) {}

    private List<String> sealedValues() {
        List<String> out = new ArrayList<>();
        sonar().ifPresent(out::add);
        for (Scope s : scopes()) {
            for (JsonNode t : json.readTree(s.targets())) {
                JsonNode sealed = t.get("authSealed");
                if (sealed != null && sealed.isString()) {
                    out.add(sealed.asString());
                }
            }
        }
        return out;
    }

    private java.util.Optional<String> sonar() {
        return jdbc.sql("SELECT value ->> 'tokenSealed' FROM platform_settings WHERE key = :k").param("k", SonarQubeClient.SETTINGS_KEY)
                .query(String.class).optional().filter(v -> !v.isBlank());
    }

    private List<Scope> scopes() {
        return jdbc.sql("SELECT id, targets::text AS t FROM security_scopes WHERE targets::text LIKE '%authSealed%'")
                .query((rs, i) -> new Scope(rs.getObject("id", UUID.class), rs.getString("t"))).list();
    }

    @Override
    public Count count(CredentialCipher cipher) {
        List<String> values = sealedValues();
        return new Count(values.size(), (int) values.stream().filter(v -> !cipher.isCurrentKey(v)).count());
    }

    @Override
    @Transactional
    public int reencrypt(CredentialCipher cipher) {
        int changed = 0;
        String token = sonar().orElse(null);
        if (token != null && !cipher.isCurrentKey(token)) {
            changed += jdbc.sql("""
                    UPDATE platform_settings SET value = jsonb_set(value, '{tokenSealed}', to_jsonb(CAST(:n AS text)))
                     WHERE key = :k AND value ->> 'tokenSealed' = :o
                    """).param("n", cipher.reencrypt(token, "platform_settings:" + SonarQubeClient.SETTINGS_KEY))
                    .param("k", SonarQubeClient.SETTINGS_KEY).param("o", token).update();
        }
        for (Scope s : scopes()) {
            ArrayNode targets = (ArrayNode) json.readTree(s.targets());
            int here = 0;
            for (JsonNode t : targets) {
                JsonNode sealed = t.get("authSealed");
                if (sealed != null && sealed.isString() && !cipher.isCurrentKey(sealed.asString())) {
                    ((ObjectNode) t).put("authSealed", cipher.reencrypt(sealed.asString(), "security_scopes:" + s.id()));
                    here++;
                }
            }
            if (here > 0 && jdbc.sql("UPDATE security_scopes SET targets = CAST(:n AS jsonb) WHERE id = :id AND targets::text = :o")
                    .param("n", json.writeValueAsString(targets)).param("id", s.id()).param("o", s.targets()).update() == 1) {
                changed += here;
            }
        }
        return changed;
    }
}
