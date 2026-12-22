package dev.exchangehub.emulator.support;

import dev.exchangehub.emulator.EmulatorApplication;
import dev.exchangehub.emulator.delivery.DeliveryWorker;
import dev.exchangehub.emulator.execution.ExecutionWorker;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The real emulator application against real PostgreSQL, started once per JVM on its own port, reset before each
 * test. Schedulers are off: tests drive the workers with {@link #pump()}.
 */
public final class Emulator {

    public static final Instant START = Instant.parse("2026-12-21T09:00:00Z");
    public static final String CLIENT_TOKEN = "module-test-client-token";
    public static final String ADMIN_TOKEN = "module-test-admin-token";
    public static final String SECRET = "module-test-hmac-secret-0123456789";
    public static final JsonMapper JSON = JsonMapper.builder().build();

    private static Emulator instance;

    public final MutableClock clock = new MutableClock(START);
    public final CallbackReceiver receiver = new CallbackReceiver();
    public final int port;
    private final TestDb.Db db = TestDb.get();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private ConfigurableApplicationContext ctx;

    public static synchronized Emulator get() {
        if (instance == null) {
            instance = new Emulator();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                if (instance.ctx != null) {
                    instance.ctx.close();
                }
            }));
        }
        return instance;
    }

    private Emulator() {
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        ctx = start(port, CLIENT_TOKEN, ADMIN_TOKEN, SECRET);
    }

    /** Starts an emulator context; used for the shared instance and for fail-fast tests (port 0). */
    public ConfigurableApplicationContext start(int serverPort, String clientToken, String adminToken, String secret) {
        return start(serverPort, clientToken, adminToken, secret, receiver.url());
    }

    public ConfigurableApplicationContext start(int serverPort, String clientToken, String adminToken, String secret,
            String callbackUrl, String... extraArgs) {
        java.util.List<String> args = new java.util.ArrayList<>(java.util.List.of(
                "--spring.config.name=" + EmulatorApplication.CONFIG_NAME,
                "--server.port=" + serverPort,
                "--spring.datasource.url=" + db.url(),
                "--spring.datasource.username=" + db.user(),
                "--spring.datasource.password=" + db.password(),
                "--emulator.client-token=" + clientToken,
                "--emulator.admin-token=" + adminToken,
                "--emulator.callback-url=" + callbackUrl,
                "--emulator.hmac-secret=" + secret,
                "--emulator.scheduler-enabled=false"));
        args.addAll(java.util.List.of(extraArgs));
        return new SpringApplicationBuilder(EmulatorApplication.class)
                .initializers(c -> c.getBeanFactory().registerSingleton("testClock", clock))
                .run(args.toArray(String[]::new));
    }

    private String[] sharedArgs = {};

    public void restart() {
        ctx.close();
        ctx = start(port, CLIENT_TOKEN, ADMIN_TOKEN, SECRET, receiver.url(), sharedArgs);
    }

    /** Restarts the shared emulator with extra arguments (for example the test-only dedup switch). */
    public void restartWith(String... extraArgs) {
        sharedArgs = extraArgs;
        restart();
    }

    /** Back to the default configuration after a test that changed it. */
    public void ensureDefaultConfig() {
        if (sharedArgs.length > 0) {
            restartWith();
        }
    }

    public ConfigurableApplicationContext context() {
        return ctx;
    }

    public void reset() {
        clock.set(START);
        receiver.reset();
        try (Connection c = DriverManager.getConnection(db.url(), db.user(), db.password());
             Statement st = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("select tablename from pg_tables where schemaname = 'public'")) {
                while (rs.next()) {
                    if (!rs.getString(1).equals("flyway_schema_history")) {
                        tables.add(rs.getString(1));
                    }
                }
            }
            st.execute("truncate table " + String.join(", ", tables) + " restart identity cascade");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- driving workers --------------------------------------------------------------------------------

    /** Runs the execution and delivery workers until nothing is due at the current clock time. */
    public int pump() {
        int total = 0;
        for (int i = 0; i < 100; i++) {
            int n = ctx.getBean(ExecutionWorker.class).runOnce() + ctx.getBean(DeliveryWorker.class).runOnce();
            total += n;
            if (n == 0) {
                return total;
            }
        }
        throw new IllegalStateException("pump did not settle");
    }

    public int advanceAndPump(Duration d) {
        clock.advance(d);
        return pump();
    }

    // ---- HTTP -------------------------------------------------------------------------------------------

    public Res call(String method, String path, String body, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30));
        headers.forEach(b::header);
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, String> h = new LinkedHashMap<>();
            r.headers().map().forEach((k, v) -> h.put(k.toLowerCase(), String.join(",", v)));
            JsonNode json = null;
            try {
                json = r.body().isEmpty() ? null : JSON.readTree(r.body());
            } catch (RuntimeException ignored) {
                // not JSON
            }
            return new Res(r.statusCode(), r.body(), json, h);
        } catch (IOException e) {
            throw new IllegalStateException("emulator call failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** @return true if the client gave up waiting (read timeout), as the app's HTTP client would */
    public boolean submitTimesOut(UUID key, String reference, Duration timeout) {
        UUID attempt = UUID.randomUUID();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/operations"))
                .POST(HttpRequest.BodyPublishers.ofString(submitBody(key, attempt, reference, "1.00")))
                .header("Content-Type", "application/json")
                .header("X-Client-Token", CLIENT_TOKEN)
                .header("X-Attempt-Id", attempt.toString())
                .timeout(timeout)
                .build();
        try {
            http.send(req, HttpResponse.BodyHandlers.ofString());
            return false;
        } catch (java.net.http.HttpTimeoutException e) {
            return true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public Res client(String method, String path, String body) {
        return call(method, path, body, Map.of("X-Client-Token", CLIENT_TOKEN, "X-Attempt-Id", UUID.randomUUID().toString()));
    }

    public Res admin(String method, String path, String body) {
        return call(method, path, body, Map.of("X-Admin-Token", ADMIN_TOKEN));
    }

    public static String submitBody(UUID key, String reference, String amount) {
        return submitBody(key, UUID.randomUUID(), reference, amount);
    }

    public static String submitBody(UUID key, UUID attemptId, String reference, String amount) {
        return """
                {"operationKey":"%s","attemptId":"%s","operationType":"ISSUE_CERTIFICATE","payload":{"reference":"%s","amount":%s}}"""
                .formatted(key, attemptId, reference, amount == null ? "null" : "\"" + amount + "\"");
    }

    /** Submit with an explicit attempt id in both header and body. */
    public Res submit(UUID key, UUID attemptId, String reference, String amount) {
        return call("POST", "/api/v1/operations", submitBody(key, attemptId, reference, amount),
                Map.of("X-Client-Token", CLIENT_TOKEN, "X-Attempt-Id", attemptId.toString()));
    }

    public Res submit(UUID key, String reference, String amount) {
        return submit(key, UUID.randomUUID(), reference, amount);
    }

    public Res status(UUID key, UUID attemptId) {
        return call("GET", "/api/v1/operations/" + key, null,
                Map.of("X-Client-Token", CLIENT_TOKEN, "X-Attempt-Id", attemptId.toString()));
    }

    public Res status(UUID key) {
        return status(key, UUID.randomUUID());
    }

    /** Applies a fault config: everything off, immediate execution, plus the given switches. */
    public Res setFaults(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unavailable", false);
        m.put("loseResponseNext", 0);
        m.put("loseResponseDelayMs", 1500);
        m.put("rejectContentNext", 0);
        m.put("duplicateDeliveryNext", 0);
        m.put("resultDelayMs", 0);
        m.put("reorderNext", 0);
        m.put("dropResultNext", 0);
        m.put("rateLimitNext", 0);
        m.put("executionDelayMs", 0);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return admin("PUT", "/api/v1/admin/faults", JSON.writeValueAsString(m));
    }

    public long executionCount(UUID key) {
        return admin("GET", "/api/v1/admin/operations/" + key + "/executions", null).at("/executionCount").asLong(-1);
    }

    public long count(String sql, Object... args) {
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

    public static String sign(String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
