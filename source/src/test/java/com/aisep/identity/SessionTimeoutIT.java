package com.aisep.identity;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("FR-AUTH-004")
@Tag("FR-AUTH-009")
class SessionTimeoutIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("timeouts");

    @DynamicPropertySource
    static void shortTimeouts(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.security.session-idle", "2s");
        props.put("aisep.security.session-absolute", "4s");
        props.put("aisep.security.login-limit-per-ip", "3");
        TestProperties.register(registry, props);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;

    @Test
    void idleAndAbsoluteTimeoutsEndSessions() throws InterruptedException {
        UserSummary user = newUser(accounts, Role.USER, false, false);

        TestHttp idle = new TestHttp(port);
        assertThat(idle.login(user.username(), PASSWORD).status()).isEqualTo(200);
        Thread.sleep(2600);
        assertThat(idle.get("/api/v1/auth/me").status()).as("idle timeout").isEqualTo(401);

        TestHttp busy = new TestHttp(port);
        assertThat(busy.login(user.username(), PASSWORD).status()).isEqualTo(200);
        for (int i = 0; i < 3; i++) {
            Thread.sleep(1000);
            assertThat(busy.get("/api/v1/auth/me").status()).as("active at %d s", i + 1).isEqualTo(200);
        }
        Thread.sleep(1600);
        assertThat(busy.get("/api/v1/auth/me").status()).as("absolute timeout").isEqualTo(401);

        // Two logins used the address quota of 3; the fourth attempt is throttled.
        new TestHttp(port).login(user.username(), "Wrong-Password-123");
        TestHttp.Response throttled = new TestHttp(port).login(user.username(), PASSWORD);
        assertThat(throttled.status()).isEqualTo(429);
        assertThat(throttled.json().get("code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(throttled.header("Retry-After")).isNotBlank();
    }
}
