package com.aisep.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

/** D-239: a transaction chosen as a deadlock victim is run again, so both callers succeed. */
@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@Import(DeadlockRetryIT.Config.class)
@Tag("NFR-CAP-01")
class DeadlockRetryIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("deadlock");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, TestProperties.forDatabase(DATABASE));
    }

    @TestConfiguration
    static class Config {
        @Bean
        Crossing crossing(JdbcClient jdbc) {
            return new Crossing(jdbc);
        }
    }

    /** Locks two rows in the given order, waiting at a barrier between them on the first attempt. */
    public static class Crossing {
        final JdbcClient jdbc;
        final AtomicInteger calls = new AtomicInteger();
        volatile CyclicBarrier barrier;

        Crossing(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        public void prepare() {
            barrier = new CyclicBarrier(2);
            calls.set(0);
        }

        public int calls() {
            return calls.get();
        }

        @Transactional
        public void lock(java.util.UUID first, java.util.UUID second) throws Exception {
            int call = calls.incrementAndGet();
            touch(first);
            if (call <= 2) {
                barrier.await(10, TimeUnit.SECONDS);
            }
            touch(second);
        }

        private void touch(java.util.UUID user) {
            jdbc.sql("UPDATE users SET display_name = display_name || '+' WHERE id = :id").param("id", user).update();
        }
    }

    @Autowired Crossing crossing;
    @Autowired JdbcClient jdbc;
    @Autowired com.aisep.identity.api.UserAccounts accounts;

    @Test
    void theDeadlockVictimIsRunAgain() throws Exception {
        java.util.UUID one = com.aisep.identity.IdentityTestSupport.newUser(accounts, com.aisep.identity.api.Role.USER, false, false).id();
        java.util.UUID two = com.aisep.identity.IdentityTestSupport.newUser(accounts, com.aisep.identity.api.Role.USER, false, false).id();
        crossing.prepare();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> a = CompletableFuture.runAsync(() -> run(one, two), pool);
            CompletableFuture<Void> b = CompletableFuture.runAsync(() -> run(two, one), pool);
            CompletableFuture.allOf(a, b).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(crossing.calls()).as("one victim ran twice").isEqualTo(3);
        assertThat(jdbc.sql("SELECT sum(length(display_name) - length(replace(display_name, '+', ''))) FROM users WHERE id IN (:a, :b)")
                .param("a", one).param("b", two).query(Integer.class).single()).as("both transactions committed exactly once").isEqualTo(4);
    }

    private void run(java.util.UUID first, java.util.UUID second) {
        try {
            crossing.lock(first, second);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
