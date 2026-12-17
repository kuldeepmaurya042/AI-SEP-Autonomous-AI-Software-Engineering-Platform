package com.aisep.access;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Deny by default (SEC-01): every endpoint of the application declares its operation; the build
 * fails otherwise. An endpoint without a declaration is also refused at run time.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Import(EndpointDeclarationIT.Undeclared.class)
@Tag("SEC-01") @Tag("SEC-02")
class EndpointDeclarationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("endpoints");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Undeclared {
        @RestController
        static class UndeclaredProbe {
            @GetMapping("/api/v1/system/undeclared-probe")
            String probe() {
                return "should never be returned";
            }
        }
    }

    @LocalServerPort int port;
    @Autowired com.aisep.identity.api.UserAccounts accounts;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Test
    void everyApplicationEndpointDeclaresItsOperation() {
        List<String> missing = new ArrayList<>();
        List<String> unresolvableProject = new ArrayList<>();
        int checked = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mappings.getHandlerMethods().entrySet()) {
            HandlerMethod method = entry.getValue();
            if (!method.getBeanType().getPackageName().startsWith("com.aisep")
                    || method.getBeanType().equals(Undeclared.UndeclaredProbe.class)) {
                continue;
            }
            checked++;
            RequiresAccess declaration = declaration(method);
            if (declaration == null) {
                missing.add(entry.getKey() + " -> " + method.getShortLogMessage());
                continue;
            }
            Operation op = declaration.value();
            if (op.spec().projectScoped() && declaration.projectIdParam().isEmpty()
                    && (declaration.resourceType().isEmpty() || declaration.resourceIdParam().isEmpty())) {
                unresolvableProject.add(entry.getKey() + " -> " + op);
            }
        }
        assertThat(checked).isGreaterThan(20);
        assertThat(missing).as("endpoints without @RequiresAccess").isEmpty();
        assertThat(unresolvableProject).as("project operations without a server-side project source").isEmpty();
    }

    /**
     * BR-01: no self-registration. The only state-changing endpoints open to anonymous callers are
     * sign-in, the one-time first-administrator setup (BootstrapIT) and password reset; the only
     * endpoint that creates an account is the administrators' one.
     */
    @Test
    @org.junit.jupiter.api.Tag("BR-01")
    void onlyAnAdministratorCreatesAccounts() {
        java.util.Set<String> publicWrites = new java.util.TreeSet<>();
        java.util.Set<String> creators = new java.util.TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mappings.getHandlerMethods().entrySet()) {
            HandlerMethod method = entry.getValue();
            RequiresAccess declaration = declaration(method);
            if (declaration == null || !method.getBeanType().getPackageName().startsWith("com.aisep")) {
                continue;
            }
            java.util.Set<org.springframework.web.bind.annotation.RequestMethod> verbs = entry.getKey().getMethodsCondition().getMethods();
            boolean writes = verbs.isEmpty() || verbs.stream().anyMatch(v -> v != org.springframework.web.bind.annotation.RequestMethod.GET
                    && v != org.springframework.web.bind.annotation.RequestMethod.HEAD);
            String path = String.join(",", entry.getKey().getPatternValues());
            if (writes && declaration.value().spec().audience() == com.aisep.access.api.Audience.PUBLIC) {
                publicWrites.add(verbs + " " + path);
            }
            if (declaration.value() == Operation.USER_CREATE) {
                creators.add(verbs + " " + path);
            }
        }
        assertThat(publicWrites).containsExactlyInAnyOrder("[POST] /api/v1/auth/login", "[POST] /api/v1/setup",
                "[POST] /api/v1/auth/password/reset-request", "[POST] /api/v1/auth/password/reset");
        assertThat(creators).containsExactly("[POST] /api/v1/admin/users");
        assertThat(Operation.USER_CREATE.spec().audience()).isEqualTo(com.aisep.access.api.Audience.ADMIN);

        var user = com.aisep.identity.IdentityTestSupport.newUser(accounts, com.aisep.identity.api.Role.USER, false, false);
        Map<String, Object> account = Map.of("username", "selfmade" + System.nanoTime(), "email", "self@example.test",
                "displayName", "Self", "role", "USER");
        assertThat(new TestHttp(port).post("/api/v1/admin/users", account).status()).isEqualTo(401);
        TestHttp signedIn = new TestHttp(port);
        assertThat(signedIn.login(user.username(), com.aisep.identity.IdentityTestSupport.PASSWORD).status()).isEqualTo(200);
        assertThat(signedIn.post("/api/v1/admin/users", account).status()).isEqualTo(403);
    }

    @Test
    void anUndeclaredEndpointIsRefusedAtRunTime() {
        var user = com.aisep.identity.IdentityTestSupport.newUser(accounts, com.aisep.identity.api.Role.ADMIN, false, false);
        TestHttp http = new TestHttp(port);
        assertThat(http.login(user.username(), com.aisep.identity.IdentityTestSupport.PASSWORD).status()).isEqualTo(200);
        TestHttp.Response response = http.get("/api/v1/system/undeclared-probe");
        assertThat(response.status()).isEqualTo(403);
        assertThat(response.body()).doesNotContain("should never be returned");
    }

    private static RequiresAccess declaration(HandlerMethod method) {
        RequiresAccess onMethod = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), RequiresAccess.class);
        return onMethod != null ? onMethod : AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), RequiresAccess.class);
    }
}
