package com.aisep.identity;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.UserAdministration;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Own database, so it controls exactly how many administrators exist (FR-USR-011). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("FR-USR-011")
class LastAdminIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("lastadmin");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired UserAdministration administration;
    @Autowired JdbcClient jdbc;

    @Test
    void theLastUsableAdministratorIsProtectedEvenAgainstConcurrentChanges() throws Exception {
        UserSummary only = newUser(accounts, Role.ADMIN, false, false);
        TestHttp admin = new TestHttp(port);
        admin.login(only.username(), PASSWORD);
        String path = "/api/v1/admin/users/" + only.id();

        for (String action : List.of("/deactivate", "/lock")) {
            TestHttp.Response refused = admin.post(path + action, Map.of());
            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.json().get("code").asString()).isEqualTo("LAST_ADMIN");
        }
        String etag = admin.get(path).header("ETag");
        assertThat(admin.send("PATCH", path, Map.of("role", "USER"), "If-Match", etag).status()).isEqualTo(409);

        UserSummary second = newUser(accounts, Role.ADMIN, false, false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                CountDownLatch start = new CountDownLatch(1);
                Callable<Boolean> a = attempt(start, only.id(), second.id());
                Callable<Boolean> b = attempt(start, second.id(), only.id());
                Future<Boolean> fa = pool.submit(a);
                Future<Boolean> fb = pool.submit(b);
                start.countDown();
                int succeeded = (fa.get() ? 1 : 0) + (fb.get() ? 1 : 0);
                assertThat(succeeded).as("round %d", round).isEqualTo(1);
                assertThat(usableAdmins()).isEqualTo(1);
                UUID disabled = fa.get() ? second.id() : only.id();
                UUID remaining = fa.get() ? only.id() : second.id();
                administration.activate(remaining, disabled);
                assertThat(usableAdmins()).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private Callable<Boolean> attempt(CountDownLatch start, UUID actor, UUID target) {
        return () -> {
            start.await();
            try {
                administration.deactivate(actor, target);
                return true;
            } catch (UserAdministration.LastAdmin e) {
                return false;
            }
        };
    }

    private long usableAdmins() {
        return jdbc.sql("SELECT count(*) FROM users WHERE role = 'ADMIN' AND status = 'ACTIVE' AND NOT admin_locked")
                .query(Long.class).single();
    }
}
