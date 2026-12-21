package dev.exchangehub.app.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Database selection for integration tests (ADR-0007):
 * <ul>
 *   <li>{@code TEST_DB_URL} set (local machine without Docker) → use that PostgreSQL server;</li>
 *   <li>otherwise (CI) → one Testcontainers {@code postgres:17} for the whole JVM.</li>
 * </ul>
 * In both cases two separate databases are created: one for the app and one for the emulator (D08).
 */
public final class TestDatabases {

    public static final String APP_DB = "exchange_hub_test";
    public static final String EMULATOR_DB = "emulator_test";

    public record Db(String url, String user, String password) { }

    private static Db admin;
    private static PostgreSQLContainer container;

    private TestDatabases() { }

    public static synchronized Db app() {
        return database(APP_DB);
    }

    public static synchronized Db emulator() {
        return database(EMULATOR_DB);
    }

    public static synchronized String mode() {
        admin();
        return container == null ? "external PostgreSQL (TEST_DB_URL)" : "Testcontainers postgres:17";
    }

    private static Db database(String name) {
        Db a = admin();
        ensureDatabase(a, name);
        String base = a.url().substring(0, a.url().lastIndexOf('/') + 1);
        return new Db(base + name, a.user(), a.password());
    }

    private static Db admin() {
        if (admin != null) {
            return admin;
        }
        String url = System.getenv("TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            String user = env("TEST_DB_USER", "postgres");
            admin = new Db(url, user, env("TEST_DB_PASSWORD", ""));
        } else {
            container = new PostgreSQLContainer("postgres:17-alpine");
            container.start();
            admin = new Db(container.getJdbcUrl(), container.getUsername(), container.getPassword());
        }
        return admin;
    }

    private static void ensureDatabase(Db a, String name) {
        try (Connection c = DriverManager.getConnection(a.url(), a.user(), a.password());
             Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("select 1 from pg_database where datname = '" + name + "'")) {
                if (rs.next()) {
                    return;
                }
            }
            st.execute("create database " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot prepare test database " + name + " on " + a.url(), e);
        }
    }

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return v == null ? def : v;
    }
}
