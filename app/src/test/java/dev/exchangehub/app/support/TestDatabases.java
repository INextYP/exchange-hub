package dev.exchangehub.app.support;

import java.sql.Connection;
import java.sql.DriverManager;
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
 * <p>{@code TEST_DB_SUFFIX} (empty by default) is appended to every test database name, so parallel worktrees on one server
 * use their own databases and never drop each other's ({@code TEST_DB_SUFFIX=_op ./gradlew ...}). Never rename them in code.
 */
public final class TestDatabases {

    public static final String APP_DB = "exchange_hub_test";
    public static final String EMULATOR_DB = "emulator_test";

    public record Db(String url, String user, String password) { }

    private static Db admin;
    private static PostgreSQLContainer container;

    private TestDatabases() { }

    /** A separate, freshly created database for tests that start their own application context. */
    public static synchronized Db named(String name) {
        return database(name);
    }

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

    /** {@code base} plus the {@code TEST_DB_SUFFIX} environment variable (empty by default). */
    public static String withSuffix(String base) {
        return suffixed(base, System.getenv("TEST_DB_SUFFIX"));
    }

    static String suffixed(String base, String suffix) {
        String s = suffix == null ? "" : suffix;
        if (!s.matches("[a-z0-9_]{0,24}")) {
            throw new IllegalArgumentException("TEST_DB_SUFFIX must match [a-z0-9_]{0,24}, got '" + s + "'");
        }
        return base + s;
    }

    private static Db database(String baseName) {
        String name = withSuffix(baseName);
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

    private static final java.util.Set<String> RECREATED = new java.util.HashSet<>();

    /**
     * Drops and recreates the test database once per test JVM: migrations are applied to a clean schema every run,
     * so an edited, not yet released migration never trips Flyway's checksum validation. Only the two test-only
     * databases named above are touched.
     */
    private static synchronized void ensureDatabase(Db a, String name) {
        if (!RECREATED.add(name)) {
            return;
        }
        try (Connection c = DriverManager.getConnection(a.url(), a.user(), a.password());
             Statement st = c.createStatement()) {
            st.execute("drop database if exists " + name + " with (force)");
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
