package com.aisep;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.platform.api.MissingSecretException;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;

/** Start-up from a single external configuration file, and refusal without secrets. */
@Tag("FR-CFG-001")
@Tag("FR-CFG-004")
@Tag("DATA-02")
class StartupConfigurationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("startup");

    @Test
    void startsFromOneExternalYamlFileAndAppliesMigrations(@TempDir Path dir) throws Exception {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        StringBuilder yaml = new StringBuilder();
        props.forEach((key, value) -> yaml.append(key).append(": \"").append(value).append("\"\n"));
        yaml.append("server.port: 0\n");
        Path config = dir.resolve("application.yml");
        Files.writeString(config, yaml);

        try (ConfigurableApplicationContext context =
                AisepApplication.createApplication()
                        .run("--spring.config.location=file:" + config)) {
            // The application role has no rights on Flyway's table; inspect it as superuser.
            Integer migrations =
                    org.springframework.jdbc.core.simple.JdbcClient.create(
                                    EmbeddedPostgresSupport.superuser(DATABASE))
                            .sql("SELECT count(*) FROM flyway_schema_history WHERE success")
                            .query(Integer.class)
                            .single();
            assertThat(migrations).isGreaterThanOrEqualTo(4);
            assertThat(context.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto"))
                    .isEqualTo("validate");
        }
    }

    @Test
    void refusesToStartWithoutTheMasterKeyAndNamesIt() {
        List<String> args = new ArrayList<>();
        TestProperties.forDatabase(DATABASE).forEach((key, value) -> {
            if (!key.equals("aisep.crypto.master-keys")) {
                args.add("--" + key + "=" + value);
            }
        });
        args.add("--server.port=0");

        assertThatThrownBy(() -> AisepApplication.createApplication().run(args.toArray(String[]::new)))
                .hasRootCauseInstanceOf(MissingSecretException.class)
                .rootCause()
                .hasMessageContaining("AISEP_MASTER_KEYS");
    }
}
