package com.aisep.audit.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditQuery;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Uses its own database because it deliberately breaks the chain. */
@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
@Tag("FR-AUD-003")
class AuditTamperIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("audit_tamper");

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @Autowired AuditRecorder recorder;
    @Autowired AuditQuery query;

    @Test
    void verifierReportsTheFirstTamperedRecord() throws Exception {
        for (int i = 1; i <= 5; i++) {
            recorder.recordIndependently(
                    AuditEvent.bySystem("TEST_EVENT", null, Map.of("n", i), AuditEvent.Outcome.SUCCESS));
        }
        assertThat(query.verifyChain().intact()).isTrue();

        // A database superuser bypasses grants and the trigger, as an attacker with host access would.
        try (Connection c = EmbeddedPostgresSupport.superuser(DATABASE).getConnection();
                Statement s = c.createStatement()) {
            s.execute("ALTER TABLE audit_log DISABLE TRIGGER audit_log_append_only");
            s.execute("UPDATE audit_log SET outcome = 'FAILURE' WHERE seq = 3");
            s.execute("ALTER TABLE audit_log ENABLE TRIGGER audit_log_append_only");
        }

        AuditQuery.VerificationResult result = query.verifyChain();
        assertThat(result.intact()).isFalse();
        assertThat(result.firstBrokenSeq()).isEqualTo(3L);
        assertThat(result.recordsChecked()).isEqualTo(2);
    }
}
