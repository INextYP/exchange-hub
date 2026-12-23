package dev.exchangehub.app.support;

import dev.exchangehub.app.ExchangeHubApplication;
import dev.exchangehub.app.dispatch.Dispatcher;
import dev.exchangehub.app.inbound.InboundReprocessor;
import dev.exchangehub.emulator.EmulatorApplication;
import dev.exchangehub.emulator.delivery.DeliveryWorker;
import dev.exchangehub.emulator.execution.ExecutionWorker;
import java.io.IOException;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * The system under test: the real app and the real emulator as two separate Spring contexts on their own ports with
 * their own databases, talking over real HTTP (ADR-0007). Started once per JVM, reset before every test.
 * Background schedulers are disabled; tests drive the workers explicitly via {@link #pump()}.
 */
public final class TestSystem {

    public static final Instant START = Instant.parse("2026-12-21T09:00:00Z");
    public static final String HMAC_SECRET = "test-hmac-secret-0123456789abcdef";
    public static final String CLIENT_TOKEN = "test-emulator-client-token";
    public static final String ADMIN_TOKEN = "test-emulator-admin-token";

    /** Demo users (same names as the seed; passwords for tests only). */
    public static final List<String[]> USERS = List.of(
            new String[] {"initiator1", "Инициатор Один", "INITIATOR"},
            new String[] {"initiator2", "Инициатор Два", "INITIATOR"},
            new String[] {"operator1", "Оператор Один", "OPERATOR"},
            new String[] {"operator2", "Оператор Два", "OPERATOR"}, // H17.5: two operators at once (test only, not in the demo seed)
            new String[] {"supervisor1", "Руководитель Один", "SUPERVISOR"});

    public static String passwordOf(String username) {
        return "demo-" + username;
    }

    private static TestSystem instance;

    public final MutableClock clock = new MutableClock(START);
    public final FixedRandom random = new FixedRandom(0.0);
    public final TestFaults.Dispatch dispatchFaults = new TestFaults.Dispatch();
    public final TestFaults.Inbound inboundFaults = new TestFaults.Inbound();
    /** The reconciliation job waits here until a test runs it (see {@link ManualExecutor}). */
    public final ManualExecutor reconciliationJobs = new ManualExecutor();
    public final int appPort;
    public final int emulatorPort;
    private final TestDatabases.Db appDb;
    private final TestDatabases.Db emulatorDb;
    private ConfigurableApplicationContext app;
    private ConfigurableApplicationContext emulator;

    public static synchronized TestSystem get() {
        if (instance == null) {
            instance = new TestSystem();
            Runtime.getRuntime().addShutdownHook(new Thread(instance::stopAll));
        }
        return instance;
    }

    private TestSystem() {
        appPort = freePort();
        emulatorPort = freePort();
        appDb = TestDatabases.app();
        emulatorDb = TestDatabases.emulator();
        startEmulator();
        startApp();
    }

    /** The read timeout the running app actually bound ({@code exchange-hub.emulator.read-timeout}). */
    public java.time.Duration emulatorReadTimeout() {
        return org.springframework.boot.convert.DurationStyle.detectAndParse(
                app.getEnvironment().getRequiredProperty("exchange-hub.emulator.read-timeout"));
    }

    public String appUrl() {
        return "http://localhost:" + appPort;
    }

    public String emulatorUrl() {
        return "http://localhost:" + emulatorPort;
    }

    public ConfigurableApplicationContext app() {
        return app;
    }

    public ConfigurableApplicationContext emulator() {
        return emulator;
    }

    public TestDatabases.Db appDb() {
        return appDb;
    }

    public TestDatabases.Db emulatorDb() {
        return emulatorDb;
    }

    // ---- lifecycle --------------------------------------------------------------------------------------

    /** Starts the app context again after {@link #stopApp()}: same database, same port (D07, H14). */
    public void startApp() {
        startApp(java.util.Map.of());
    }

    /** The app process is down: connections to its port are refused until {@link #startApp()}. */
    public void stopApp() {
        app.close();
    }

    /** One pass of the emulator's execution and delivery workers only (the app is not driven), e.g. while the app is down. */
    public int emulatorWorkersOnce() {
        return emulator.getBean(ExecutionWorker.class).runOnce() + emulator.getBean(DeliveryWorker.class).runOnce();
    }

    private void startApp(java.util.Map<String, String> overrides) {
        java.util.Map<String, String> props = new java.util.LinkedHashMap<>();
        props.put("server.port", String.valueOf(appPort));
        props.put("spring.datasource.url", appDb.url());
        props.put("spring.datasource.username", appDb.user());
        props.put("spring.datasource.password", appDb.password());
        props.put("exchange-hub.emulator.base-url", emulatorUrl());
        props.put("exchange-hub.emulator.client-token", CLIENT_TOKEN);
        props.put("exchange-hub.emulator.admin-token", ADMIN_TOKEN);
        // H25: no timeout override — the harness runs with the budgets of application.yml. A 500 ms read timeout fired on a
        // loaded machine and made sRace4 (OUTCOME_UNKNOWN, then 0 submissions seen) and sDemo1 (503 from the executions proxy)
        // fail once; forcing a tiny timeout reproduced both exactly. The lost-response delay is derived from the bound read
        // timeout (emulatorReadTimeout()), so changing application.yml cannot silently turn a lost response into a slow one.
        props.put("exchange-hub.inbound.hmac-secret", HMAC_SECRET);
        props.put("exchange-hub.dispatch.scheduler-enabled", "false");
        props.put("exchange-hub.inbound.scheduler-enabled", "false");
        props.put("exchange-hub.identity.seed-demo-users", "true"); // off by default (H08); the harness asks for its users
        props.put("exchange-hub.demo.seed-tasks", "0"); // the demo profile seeds 5000 tasks by default (PR8); only the seed test asks for some
        props.put("spring.profiles.active", "test");
        props.putAll(overrides); // a later duplicate would be joined, not replaced: override the key itself
        app = new SpringApplicationBuilder(ExchangeHubApplication.class)
                .initializers(ctx -> {
                    ctx.getBeanFactory().registerSingleton("testClock", clock);
                    ctx.getBeanFactory().registerSingleton("testRandom", random);
                    ctx.getBeanFactory().registerSingleton("testDispatchFaults", dispatchFaults);
                    ctx.getBeanFactory().registerSingleton("testInboundFaults", inboundFaults);
                    ctx.getBeanFactory().registerSingleton("reconciliationExecutor", reconciliationJobs);
                })
                .run(props.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }

    private void startEmulator() {
        emulator = new SpringApplicationBuilder(EmulatorApplication.class)
                .initializers(ctx -> ctx.getBeanFactory().registerSingleton("testClock", clock))
                .run(
                        "--spring.config.name=" + EmulatorApplication.CONFIG_NAME,
                        "--server.port=" + emulatorPort,
                        "--spring.datasource.url=" + emulatorDb.url(),
                        "--spring.datasource.username=" + emulatorDb.user(),
                        "--spring.datasource.password=" + emulatorDb.password(),
                        "--emulator.client-token=" + CLIENT_TOKEN,
                        "--emulator.admin-token=" + ADMIN_TOKEN,
                        "--emulator.callback-url=" + appUrl() + "/api/inbound/results",
                        "--emulator.hmac-secret=" + HMAC_SECRET,
                        "--emulator.scheduler-enabled=false",
                        // the app's test classpath carries Spring Security; the real emulator does not (review PR1 #5)
                        "--spring.autoconfigure.exclude=" + securityAutoConfigurations(),
                        "--spring.profiles.active=test");
    }

    /** Auto-configurations from the security packages, resolved at runtime (no hard-coded class names). */
    static String securityAutoConfigurations() {
        java.util.List<String> names = new java.util.ArrayList<>();
        org.springframework.boot.context.annotation.ImportCandidates
                .load(org.springframework.boot.autoconfigure.AutoConfiguration.class, TestSystem.class.getClassLoader())
                .forEach(n -> { if (n.contains(".security.")) names.add(n); });
        if (names.isEmpty()) {
            throw new IllegalStateException("no security auto-configurations found to exclude");
        }
        return String.join(",", names);
    }

    /** Runs only the app dispatcher once (no emulator execution or delivery) — for scenarios that must not race with push. */
    public int dispatchOnly() {
        return app.getBean(dev.exchangehub.app.dispatch.Dispatcher.class).runOnce();
    }

    /** Simulates an app process restart: same database, new context (D07). */
    public void restartApp() {
        restartApp(java.util.Map.of());
    }

    /** Restart with configuration overrides, e.g. a wrong {@code exchange-hub.emulator.client-token} (H11). */
    public void restartApp(java.util.Map<String, String> overrides) {
        app.close();
        startApp(overrides);
    }

    /** Simulates an emulator process restart: same database, new context (D08). */
    public void restartEmulator() {
        emulator.close();
        startEmulator();
    }

    private void stopAll() {
        if (app != null) {
            app.close();
        }
        if (emulator != null) {
            emulator.close();
        }
    }

    // ---- per-test reset ---------------------------------------------------------------------------------

    public void reset() {
        reconciliationJobs.runAll(); // a job a test left queued still holds the run guard of the database: let it finish and release it
        clock.set(START);
        random.set(0.0);
        dispatchFaults.reset();
        inboundFaults.reset();
        app.getBean(dev.exchangehub.app.inbound.SignatureRejections.class).clear();
        truncateAll(appDb, List.of("flyway_schema_history", "users"));
        truncateAll(emulatorDb, List.of("flyway_schema_history"));
        ensureUsers();
    }

    private static void truncateAll(TestDatabases.Db db, List<String> keep) {
        try (Connection c = DriverManager.getConnection(db.url(), db.user(), db.password());
             Statement st = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("select tablename from pg_tables where schemaname = 'public'")) {
                while (rs.next()) {
                    if (!keep.contains(rs.getString(1))) {
                        tables.add(rs.getString(1));
                    }
                }
            }
            if (!tables.isEmpty()) {
                st.execute("truncate table " + String.join(", ", tables) + " restart identity cascade");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("truncate failed for " + db.url(), e);
        }
    }

    private void ensureUsers() {
        BCryptPasswordEncoder enc = new BCryptPasswordEncoder(4);
        try (Connection c = DriverManager.getConnection(appDb.url(), appDb.user(), appDb.password());
             var ps = c.prepareStatement("""
                     insert into users (id, username, display_name, password_hash, role, created_at)
                     values (?, ?, ?, ?, ?, ?) on conflict (username) do nothing""")) {
            for (String[] u : USERS) {
                ps.setObject(1, UUID.nameUUIDFromBytes(u[0].getBytes()));
                ps.setString(2, u[0]);
                ps.setString(3, u[1]);
                ps.setString(4, enc.encode(passwordOf(u[0])));
                ps.setString(5, u[2]);
                ps.setObject(6, java.sql.Timestamp.from(START));
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            throw new IllegalStateException("cannot insert test users", e);
        }
    }

    // ---- driving the workers ----------------------------------------------------------------------------

    /**
     * Runs app dispatcher, inbound reprocessor, emulator executor and emulator deliverer until nothing is due at the
     * current (test) time. Does not advance the clock.
     */
    public int pump() {
        int total = 0;
        for (int i = 0; i < 100; i++) {
            int n = runQuietly(() -> app.getBean(Dispatcher.class).runOnce())
                    + app.getBean(InboundReprocessor.class).runOnce()
                    + emulator.getBean(ExecutionWorker.class).runOnce()
                    + emulator.getBean(DeliveryWorker.class).runOnce();
            total += n;
            if (n == 0) {
                return total;
            }
        }
        throw new IllegalStateException("pump did not settle after 100 rounds");
    }

    /** Advance the shared clock and pump. */
    public int advanceAndPump(java.time.Duration d) {
        clock.advance(d);
        return pump();
    }

    private static int runQuietly(java.util.function.IntSupplier s) {
        try {
            return s.getAsInt();
        } catch (TestFaults.SimulatedCrash crash) {
            return 1; // the simulated crash counts as work done; the outbox lease will expire
        }
    }

    // ---- direct SQL for assertions on things the API does not expose ------------------------------------

    public long appCount(String sql, Object... args) {
        return count(appDb, sql, args);
    }

    public long emulatorCount(String sql, Object... args) {
        return count(emulatorDb, sql, args);
    }

    /** First column of every row as text, for assertions on histories (attempt outcomes, kinds). */
    public List<String> appStrings(String sql) {
        try (Connection c = DriverManager.getConnection(appDb.url(), appDb.user(), appDb.password());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            List<String> out = new ArrayList<>();
            while (rs.next()) {
                out.add(rs.getString(1));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /** First column of every row of the emulator database as text (e.g. the set of operation keys). */
    public List<String> emulatorStrings(String sql) {
        try (Connection c = DriverManager.getConnection(emulatorDb.url(), emulatorDb.user(), emulatorDb.password());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            List<String> out = new ArrayList<>();
            while (rs.next()) {
                out.add(rs.getString(1));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public void appExecute(String sql) {
        try (Connection c = DriverManager.getConnection(appDb.url(), appDb.user(), appDb.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private static long count(TestDatabases.Db db, String sql, Object... args) {
        try (Connection c = DriverManager.getConnection(db.url(), db.user(), db.password());
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
