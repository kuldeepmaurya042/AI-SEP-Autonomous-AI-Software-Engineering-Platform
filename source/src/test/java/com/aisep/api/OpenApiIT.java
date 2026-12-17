package com.aisep.api;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

/**
 * The OpenAPI 3 document is generated from the code, covers every application endpoint and is
 * readable by administrators only (SRS 7.4, SDD 10.1). The document is written to
 * {@code target/openapi/openapi.json}, from which the release package and the API documentation take it.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("SEC-01")
class OpenApiIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("openapi");
    private static final String PATH = "/api/v1/admin/openapi.json";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Test
    void administratorsReadTheGeneratedDocumentWhichCoversEveryEndpoint() throws Exception {
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        TestHttp admin = new TestHttp(port);
        assertThat(admin.login(adminUser.username(), PASSWORD).status()).isEqualTo(200);

        TestHttp.Response response = admin.get(PATH);
        assertThat(response.status()).isEqualTo(200);
        JsonNode doc = response.json();
        assertThat(doc.get("openapi").asString()).startsWith("3.");
        assertThat(doc.get("info").get("title").asString()).isEqualTo("AI-SEP API");
        assertThat(doc.get("components").get("securitySchemes").get("session").get("in").asString()).isEqualTo("cookie");

        // Every application endpoint under /api is in the document with its method.
        JsonNode paths = doc.get("paths");
        List<String> missing = new ArrayList<>();
        int checked = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mappings.getHandlerMethods().entrySet()) {
            if (!entry.getValue().getBeanType().getPackageName().startsWith("com.aisep")) {
                continue;
            }
            for (String pattern : entry.getKey().getPatternValues()) {
                if (!pattern.startsWith("/api/")) {
                    continue;
                }
                String documented = pattern.replaceAll("\\{([^}:]+):[^}]*}", "{$1}");
                var methods = entry.getKey().getMethodsCondition().getMethods();
                for (var method : methods.isEmpty() ? List.of(org.springframework.web.bind.annotation.RequestMethod.GET) : methods) {
                    checked++;
                    JsonNode item = paths.get(documented);
                    if (item == null || item.get(method.name().toLowerCase(java.util.Locale.ROOT)) == null) {
                        missing.add(method + " " + documented);
                    }
                }
            }
        }
        assertThat(checked).isGreaterThan(200);
        assertThat(missing).as("endpoints missing from the OpenAPI document").isEmpty();
        assertThat(paths.has("/api/v1/internal/springdoc")).isFalse();

        Path out = Path.of("target", "openapi", "openapi.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, response.body(), StandardCharsets.UTF_8);

        // The frontend's API contract test reads a committed copy; it must match the code (ADR-17).
        // Update it with -Daisep.openapi.update=true.
        Path committed = Path.of("frontend", "src", "api", "openapi.json");
        String fresh = canonical(response.body());
        if (Boolean.getBoolean("aisep.openapi.update")) {
            Files.writeString(committed, fresh, StandardCharsets.UTF_8);
        }
        assertThat(Files.exists(committed) ? Files.readString(committed, StandardCharsets.UTF_8) : "")
                .as("frontend/src/api/openapi.json is out of date: run OpenApiIT with -Daisep.openapi.update=true")
                .isEqualTo(fresh);
    }

    /** Pretty-printed with the version removed, so the copy changes only when the API does. */
    private static String canonical(String json) {
        tools.jackson.databind.ObjectMapper mapper = tools.jackson.databind.json.JsonMapper.builder()
                .enable(tools.jackson.databind.SerializationFeature.INDENT_OUTPUT).build();
        tools.jackson.databind.node.ObjectNode tree = (tools.jackson.databind.node.ObjectNode) mapper.readTree(json);
        ((tools.jackson.databind.node.ObjectNode) tree.get("info")).put("version", "");
        return mapper.writeValueAsString(tree) + "\n";
    }

    @Test
    void nobodyElseReadsIt() {
        assertThat(new TestHttp(port).get(PATH).status()).isEqualTo(401);

        UserSummary user = newUser(accounts, Role.USER, false, false);
        TestHttp member = new TestHttp(port);
        assertThat(member.login(user.username(), PASSWORD).status()).isEqualTo(200);
        assertThat(member.get(PATH).status()).isEqualTo(403);

        // springdoc's own endpoint declares no operation and is refused even for an administrator.
        UserSummary adminUser = newUser(accounts, Role.ADMIN, false, false);
        TestHttp admin = new TestHttp(port);
        assertThat(admin.login(adminUser.username(), PASSWORD).status()).isEqualTo(200);
        assertThat(admin.get("/api/v1/internal/springdoc").status()).isEqualTo(403);
        assertThat(admin.get("/api/v1/internal/springdoc.yaml").status()).isIn(403, 404);
        assertThat(member.get("/api/v1/internal/springdoc").status()).isEqualTo(403);
    }
}
