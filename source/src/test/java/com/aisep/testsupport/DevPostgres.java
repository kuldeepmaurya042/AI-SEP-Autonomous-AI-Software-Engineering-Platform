package com.aisep.testsupport;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Local smoke-test helper: starts the same embedded PostgreSQL 18 with the production roles on a
 * fixed port and blocks. Passwords come from the environment (never from source).
 * Usage: {@code java -cp <test classpath> com.aisep.testsupport.DevPostgres 55432}
 */
public final class DevPostgres {

    private DevPostgres() {}

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 55432;
        String ownerPassword = required("AISEP_DB_OWNER_PASSWORD");
        String appPassword = required("AISEP_DB_PASSWORD");
        EmbeddedPostgres pg = EmbeddedPostgres.builder().setPort(port).start();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE ROLE aisep_owner LOGIN PASSWORD '" + ownerPassword.replace("'", "''") + "'");
            s.execute("CREATE ROLE aisep_app LOGIN PASSWORD '" + appPassword.replace("'", "''") + "'");
            s.execute("CREATE DATABASE aisep OWNER aisep_owner");
        }
        System.out.println("DevPostgres ready on port " + port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                pg.close();
            } catch (Exception ignored) {
                // shutting down
            }
        }));
        Thread.currentThread().join();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is not set");
        return value;
    }
}
