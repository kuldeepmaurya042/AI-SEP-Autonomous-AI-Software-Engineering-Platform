package com.aisep.platform.api;

import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Runtime-editable settings stored in {@code platform_settings} as JSON (FR-CFG-002). Callers
 * audit their own changes because they know the business meaning of each key.
 */
public interface SettingsService {

    Optional<String> rawJson(String key);

    <T> T get(String key, Class<T> type, T defaultValue);

    void put(String key, Object value, @Nullable UUID actorId);
}
