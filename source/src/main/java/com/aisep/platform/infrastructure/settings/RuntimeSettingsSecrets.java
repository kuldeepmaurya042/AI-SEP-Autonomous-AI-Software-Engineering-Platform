package com.aisep.platform.infrastructure.settings;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.spi.EncryptedValues;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Secrets stored in runtime settings sections, for key rotation (SEC-22). */
@Component
class RuntimeSettingsSecrets implements EncryptedValues {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

    private final List<SettingsSection> sections;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final RuntimeSettingsRegistry registry;

    RuntimeSettingsSecrets(List<SettingsSection> sections, JdbcClient jdbc, JsonMapper json, RuntimeSettingsRegistry registry) {
        this.sections = sections;
        this.jdbc = jdbc;
        this.json = json;
        this.registry = registry;
    }

    @Override
    public String name() {
        return "platform_settings (runtime settings)";
    }

    private record Row(String key, String value) {}

    private List<Row> rows() {
        return jdbc.sql("SELECT key, value::text AS v FROM platform_settings WHERE key LIKE 'runtime.%'")
                .query((rs, i) -> new Row(rs.getString("key"), rs.getString("v"))).list();
    }

    private List<String> secretFields(String key) {
        String section = key.substring(RuntimeSettingsRegistry.KEY_PREFIX.length());
        return sections.stream().filter(s -> s.key().equals(section)).flatMap(s -> s.fields().stream())
                .filter(f -> f.type() == SettingField.Type.SECRET).map(SettingField::name).toList();
    }

    @Override
    public Count count(CredentialCipher cipher) {
        int total = 0;
        int old = 0;
        for (Row row : rows()) {
            Map<String, Object> values = json.readValue(row.value(), MAP);
            for (String field : secretFields(row.key())) {
                Object sealed = values.get(field);
                if (sealed != null) {
                    total++;
                    old += cipher.isCurrentKey(sealed.toString()) ? 0 : 1;
                }
            }
        }
        return new Count(total, old);
    }

    @Override
    @Transactional
    public int reencrypt(CredentialCipher cipher) {
        int changed = 0;
        for (Row row : rows()) {
            Map<String, Object> values = json.readValue(row.value(), MAP);
            int before = changed;
            for (String field : secretFields(row.key())) {
                Object sealed = values.get(field);
                if (sealed != null && !cipher.isCurrentKey(sealed.toString())) {
                    values.put(field, cipher.reencrypt(sealed.toString(), "platform_settings:" + row.key() + ":" + field));
                    changed++;
                }
            }
            if (changed > before) {
                // Only if nobody saved the section meanwhile; the version is not bumped (the values did not change).
                int rows = jdbc.sql("UPDATE platform_settings SET value = CAST(:v AS jsonb) WHERE key = :k AND value::text = :old")
                        .param("v", json.writeValueAsString(values)).param("k", row.key()).param("old", row.value()).update();
                if (rows != 1) {
                    changed = before;
                }
            }
        }
        registry.evictAll();
        return changed;
    }
}
