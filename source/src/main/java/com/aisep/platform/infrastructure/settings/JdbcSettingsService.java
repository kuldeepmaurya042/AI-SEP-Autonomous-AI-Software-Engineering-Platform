package com.aisep.platform.infrastructure.settings;

import com.aisep.platform.api.SettingsService;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** {@link SettingsService} backed by the {@code platform_settings} table. */
@Service
class JdbcSettingsService implements SettingsService {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    JdbcSettingsService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> rawJson(String key) {
        return jdbc.sql("SELECT value::text FROM platform_settings WHERE key = :key")
                .param("key", key)
                .query(String.class)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public <T> T get(String key, Class<T> type, T defaultValue) {
        return rawJson(key).map(value -> json.readValue(value, type)).orElse(defaultValue);
    }

    @Override
    @Transactional
    public void put(String key, Object value, @Nullable UUID actorId) {
        jdbc.sql(
                        """
                        INSERT INTO platform_settings (key, value, updated_by, updated_at, version)
                        VALUES (:key, CAST(:value AS jsonb), :actor, now(), 0)
                        ON CONFLICT (key) DO UPDATE
                           SET value = EXCLUDED.value,
                               updated_by = EXCLUDED.updated_by,
                               updated_at = now(),
                               version = platform_settings.version + 1
                        """)
                .param("key", key)
                .param("value", json.writeValueAsString(value))
                .param("actor", actorId)
                .update();
    }
}
