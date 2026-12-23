package dev.exchangehub.emulator.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Database for emulator module tests (ADR-0007): {@code TEST_DB_URL} set (machine without Docker) → that server,
 * otherwise one Testcontainers PostgreSQL per JVM. The database {@value #NAME} (plus {@code TEST_DB_SUFFIX}, empty by default, so
 * parallel worktrees do not drop each other's database) is dropped and recreated once per JVM.
 */
public final class TestDb {

    public static final String NAME = "emulator_module_test";

    public record Db(String url, String user, String password) { }

    private static Db db;
    private static PostgreSQLContainer container;

    private TestDb() { }

    public static synchronized Db get() {
        if (db != null) {
            return db;
        }
        String suffix = env("TEST_DB_SUFFIX", "");
        if (!suffix.matches("[a-z0-9_]{0,24}")) {
            throw new IllegalArgumentException("TEST_DB_SUFFIX must match [a-z0-9_]{0,24}, got '" + suffix + "'");
        }
        String name = NAME + suffix;
        Db admin;
        String url = System.getenv("TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            admin = new Db(url, env("TEST_DB_USER", "postgres"), env("TEST_DB_PASSWORD", ""));
        } else {
            container = new PostgreSQLContainer("postgres:17-alpine");
            container.start();
            admin = new Db(container.getJdbcUrl(), container.getUsername(), container.getPassword());
        }
        try (Connection c = DriverManager.getConnection(admin.url(), admin.user(), admin.password());
             Statement st = c.createStatement()) {
            st.execute("drop database if exists " + name + " with (force)");
            st.execute("create database " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot prepare database " + name, e);
        }
        String base = admin.url().substring(0, admin.url().lastIndexOf('/') + 1);
        db = new Db(base + name, admin.user(), admin.password());
        return db;
    }

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return v == null ? def : v;
    }
}
