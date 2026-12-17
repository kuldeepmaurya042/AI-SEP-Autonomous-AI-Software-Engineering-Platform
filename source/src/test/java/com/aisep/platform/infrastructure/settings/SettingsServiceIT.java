package com.aisep.platform.infrastructure.settings;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.platform.api.SettingsService;
import com.aisep.testsupport.IntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

@Tag("FR-CFG-002")
class SettingsServiceIT extends IntegrationTest {

    record Policy(int minLength, boolean mfaRequired) {}

    @Autowired SettingsService settings;
    @Autowired JdbcClient jdbc;

    @Test
    void storesTypedValuesAndCountsVersions() {
        String key = "test.policy." + UUID.randomUUID();
        UUID admin = UUID.randomUUID();

        assertThat(settings.get(key, Policy.class, new Policy(12, false))).isEqualTo(new Policy(12, false));
        settings.put(key, new Policy(14, true), admin);
        settings.put(key, new Policy(16, true), admin);

        assertThat(settings.get(key, Policy.class, new Policy(0, false))).isEqualTo(new Policy(16, true));
        Map<String, Object> row =
                jdbc.sql("SELECT version, updated_by FROM platform_settings WHERE key = :k")
                        .param("k", key)
                        .query()
                        .singleRow();
        assertThat(row.get("version")).isEqualTo(1L);
        assertThat(row.get("updated_by")).isEqualTo(admin);
    }
}
