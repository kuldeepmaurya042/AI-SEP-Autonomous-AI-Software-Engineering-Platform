package com.aisep.api;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Requests the HTTP firewall refuses get a 400 Problem Details response, not a 403 from the error
 * page, and leave no error in the log (Phase 7 ZAP finding, D-250).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@ExtendWith(OutputCaptureExtension.class)
@Tag("ERR-01")
class RequestFirewallIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("firewall");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;

    @Test
    void refusedAddressesAreBadRequestsWithoutLoggedErrors(CapturedOutput output) {
        TestHttp user = new TestHttp(port);
        assertThat(user.login(newUser(accounts, Role.USER, false, false).username(), PASSWORD).status()).isEqualTo(200);
        for (String path : new String[] {"/api/v1/projects;x=1", "/api/v1/projects/%2e%2e/x", "/x%0d%0a"}) {
            TestHttp.Response response = user.get(path);
            assertThat(response.status()).as(path).isEqualTo(400);
            assertThat(response.header("Content-Type")).as(path).startsWith("application/problem+json");
            assertThat(response.json().get("code").asString()).as(path).isEqualTo("REQUEST_REJECTED");
            assertThat(response.body()).as(path).doesNotContain("Exception").doesNotContain("Tomcat");
        }
        assertThat(new TestHttp(port).get("/api/v1/projects;x=1").status()).isEqualTo(400);
        // An encoded slash is refused by the servlet container before Spring: a bare 400 page that
        // names neither the server nor its version.
        TestHttp.Response slash = user.get("/api/v1/projects/a%2Fb");
        assertThat(slash.status()).isEqualTo(400);
        assertThat(slash.body()).doesNotContain("Tomcat").doesNotContainPattern("\\d+\\.\\d+\\.\\d+");
        assertThat(output.getAll()).doesNotContain("has no @RequiresAccess");
    }

    @Test
    void unreadableParametersAndNulCharactersAreTheClientsError(CapturedOutput output) {
        TestHttp admin = new TestHttp(port);
        assertThat(admin.login(newUser(accounts, Role.ADMIN, false, false).username(), PASSWORD).status()).isEqualTo(200);
        // A parameter without a name (D-254).
        TestHttp.Response unnamed = admin.get("/api/v1/projects?a=1&=&b");
        assertThat(unnamed.status()).isEqualTo(400);
        assertThat(unnamed.json().get("code").asString()).isEqualTo("INVALID_PARAMETERS");
        // A NUL character reaching a query (D-254).
        TestHttp.Response nul = admin.get("/api/v1/projects?q=a%00b");
        assertThat(nul.status()).isEqualTo(400);
        assertThat(nul.json().get("code").asString()).isEqualTo("INVALID_INPUT");
        TestHttp.Response nulBody = admin.post("/api/v1/admin/disclosures", java.util.Map.of("text", "a\u0000b"));
        assertThat(nulBody.status()).isNotEqualTo(500);
        assertThat(output.getAll()).doesNotContain("Unhandled exception");
    }

    @Test
    void aBrokenMultipartBodyIsTheClientsError(CapturedOutput output) {
        TestHttp admin = new TestHttp(port);
        assertThat(admin.login(newUser(accounts, Role.ADMIN, false, false).username(), PASSWORD).status()).isEqualTo(200);
        // A boundary that never closes, as ZAP's buffer-overflow probe sends (D-252).
        TestHttp.Response response = admin.postRaw("/api/v1/admin/document-templates?format=DOCX&note=x",
                "multipart/form-data; boundary=AaB03x", "--AaB03x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"t.docx\"\r\n\r\n" + "A".repeat(5000));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().get("code").asString()).isEqualTo("INVALID_MULTIPART");
        assertThat(output.getAll()).doesNotContain("Unhandled exception");
    }
}
