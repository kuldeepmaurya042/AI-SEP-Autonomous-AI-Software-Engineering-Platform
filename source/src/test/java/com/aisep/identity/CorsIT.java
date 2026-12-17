package com.aisep.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Configured cross-origin access (SEC-11): only the listed origin gets CORS headers; others are refused. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class CorsIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("cors");
    private static final String ALLOWED = "https://ui.example.test";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.security.allowed-origins", ALLOWED + ",https://ops.example.test:8443");
        TestProperties.register(registry, props);
    }

    @LocalServerPort int port;

    @Test
    @Tag("SEC-11")
    void onlyListedOriginsMayCallTheApiAcrossOrigins() {
        TestHttp http = new TestHttp(port);
        TestHttp.Response allowed = http.raw("GET", "/api/v1/system/info", "Origin", ALLOWED);
        assertThat(allowed.status()).isEqualTo(200);
        assertThat(allowed.header("Access-Control-Allow-Origin")).isEqualTo(ALLOWED);
        assertThat(allowed.header("Access-Control-Allow-Credentials")).isEqualTo("true");

        TestHttp.Response preflight = http.raw("OPTIONS", "/api/v1/projects", "Origin", ALLOWED,
                "Access-Control-Request-Method", "POST", "Access-Control-Request-Headers", "content-type,x-xsrf-token");
        assertThat(preflight.status()).isEqualTo(200);
        assertThat(preflight.header("Access-Control-Allow-Origin")).isEqualTo(ALLOWED);
        assertThat(preflight.header("Access-Control-Allow-Methods")).contains("POST");

        TestHttp.Response other = http.raw("GET", "/api/v1/system/info", "Origin", "https://evil.example");
        assertThat(other.status()).isEqualTo(403);
        assertThat(other.header("Access-Control-Allow-Origin")).isNull();
        TestHttp.Response otherPreflight = http.raw("OPTIONS", "/api/v1/projects", "Origin", "https://evil.example",
                "Access-Control-Request-Method", "DELETE");
        assertThat(otherPreflight.status()).isEqualTo(403);
        assertThat(otherPreflight.header("Access-Control-Allow-Origin")).isNull();

        TestHttp.Response noOrigin = http.raw("GET", "/api/v1/system/info");
        assertThat(noOrigin.status()).as("same-origin and non-browser calls are unaffected").isEqualTo(200);
    }
}
