package com.aisep.testsupport;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

/**
 * One real PostgreSQL 18 server per test JVM (zonky embedded binaries). It mirrors production
 * roles: {@code aisep_owner} runs migrations, {@code aisep_app} runs the application.
 */
public final class EmbeddedPostgresSupport {

    public static final String OWNER = "aisep_owner";
    public static final String OWNER_PASSWORD = "owner-test-password";
    public static final String APP = "aisep_app";
    public static final String APP_PASSWORD = "app-test-password";
    public static final String SHARED_DATABASE = "aisep";

    private static final AtomicInteger COUNTER = new AtomicInteger();
    private static EmbeddedPostgres server;

    private EmbeddedPostgresSupport() {}

    public static synchronized EmbeddedPostgres server() {
        if (server == null) {
            try {
                // Many cached Spring contexts each keep a small pool; leave ample headroom.
                server = EmbeddedPostgres.builder().setServerConfig("max_connections", "400").start();
                execute(
                        "CREATE ROLE " + OWNER + " LOGIN PASSWORD '" + OWNER_PASSWORD + "'",
                        "CREATE ROLE " + APP + " LOGIN PASSWORD '" + APP_PASSWORD + "'",
                        "CREATE DATABASE " + SHARED_DATABASE + " OWNER " + OWNER);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return server;
    }

    /** Creates an empty database owned by the migration role, for tests that must be isolated. */
    public static String createDatabase(String prefix) {
        server();
        String name = prefix + "_" + COUNTER.incrementAndGet();
        execute("CREATE DATABASE " + name + " OWNER " + OWNER);
        return name;
    }

    public static String jdbcUrl(String database) {
        return "jdbc:postgresql://localhost:" + server().getPort() + "/" + database;
    }

    /** Superuser access, for tests that simulate tampering or inspect privileges. */
    public static DataSource superuser(String database) {
        return server().getDatabase("postgres", database);
    }

    public static String version() {
        try (Connection c = server().getPostgresDatabase().getConnection();
                Statement s = c.createStatement();
                var rs = s.executeQuery("SHOW server_version")) {
            rs.next();
            return rs.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void execute(String... statements) {
        try (Connection c = server.getPostgresDatabase().getConnection();
                Statement s = c.createStatement()) {
            for (String sql : statements) {
                s.execute(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot prepare embedded PostgreSQL", e);
        }
    }
}
