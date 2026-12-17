package com.aisep.platform.infrastructure.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@Tag("NFR-OBS-01")
@Tag("SEC-23")
class MaskingJsonLogFormatterTest {

    @Test
    void writesOneJsonObjectWithMdcAndMaskedSecrets() {
        LoggerContext context = new LoggerContext();
        Logger logger = context.getLogger("com.aisep.Test");
        LoggingEvent event =
                new LoggingEvent(
                        "fqcn",
                        logger,
                        Level.INFO,
                        "token={} for \"user\"\nnext",
                        null,
                        new Object[] {"ghp_abcdefghijklmnopqrstuvwxyz0123456789"});
        event.setMDCPropertyMap(Map.of("correlationId", "abc-123-def", "jobId", "j1"));

        String line = new MaskingJsonLogFormatter().format(event);

        assertThat(line).endsWith("}\n").doesNotContain("ghp_abc");
        Map<?, ?> parsed = JsonMapper.builder().build().readValue(line, Map.class);
        assertThat(parsed.get("level")).isEqualTo("INFO");
        assertThat(parsed.get("correlationId")).isEqualTo("abc-123-def");
        assertThat(parsed.get("jobId")).isEqualTo("j1");
        assertThat((String) parsed.get("message")).contains("****").contains("\"user\"\nnext");
    }
}
