package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.support.TestSystem;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import tools.jackson.databind.JsonNode;

/**
 * Base class for acceptance tests (docs/scenarios.md): real app + real emulator, real PostgreSQL, real HTTP.
 * No mocks of the emulator (PROMPT §8).
 */
@Tag("acceptance")
abstract class AcceptanceTest {

    protected TestSystem system;
    protected EmulatorProbe emulator;

    @BeforeEach
    void resetSystem() {
        system = TestSystem.get();
        system.reset();
        emulator = EmulatorProbe.get();
        // best effort: in the red phase the admin API may not exist yet; tests that rely on faults assert it
        emulator.setFaults(faults());
    }

    /** Fault config with all faults off and immediate execution; callers add switches. */
    protected static Map<String, Object> faults(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unavailable", false);
        m.put("loseResponseNext", 0);
        // H25: one second above the app's bound read timeout, so a lost response really is lost whatever application.yml says
        m.put("loseResponseDelayMs", TestSystem.get().emulatorReadTimeout().toMillis() + 1000);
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
        return m;
    }

    protected void setFaults(Object... kv) {
        Api.Res r = emulator.setFaults(faults(kv));
        assertThat(r.status()).as("emulator admin API: set faults %s", r).isEqualTo(200);
    }

    // ---- task helpers -----------------------------------------------------------------------------------

    protected static Map<String, Object> taskInput(String reference) {
        return taskInput("ISSUE_CERTIFICATE", reference, "100.00", null);
    }

    protected static Map<String, Object> taskInput(String type, String reference, String amount, String comment) {
        Map<String, Object> m = new HashMap<>();
        m.put("operationType", type);
        m.put("reference", reference);
        m.put("amount", amount);
        m.put("comment", comment);
        return m;
    }

    protected static Api.Res create(Api api, UUID key, Map<String, Object> input) {
        return api.post("/api/tasks", input, Map.of("Idempotency-Key", key.toString()));
    }

    /** Creates a task as initiator1 and returns its id; asserts 201. */
    protected UUID createTask(String reference) {
        return createTask(Api.as("initiator1"), taskInput(reference));
    }

    protected UUID createTask(Api api, Map<String, Object> input) {
        Api.Res r = create(api, UUID.randomUUID(), input);
        assertThat(r.status()).as("create task: %s", r).isEqualTo(201);
        return UUID.fromString(r.at("/task/id").asString());
    }

    /** Operator view of a task (attempts, inbound messages, audit). */
    protected JsonNode details(UUID taskId) {
        Api.Res r = Api.as("operator1").get("/api/operator/tasks/" + taskId);
        assertThat(r.status()).as("operator task details: %s", r).isEqualTo(200);
        return r.json();
    }

    protected String state(UUID taskId) {
        return details(taskId).at("/task/state").asString();
    }

    protected JsonNode initiatorView(UUID taskId) {
        Api.Res r = Api.as("initiator1").get("/api/tasks/" + taskId);
        assertThat(r.status()).as("initiator task view: %s", r).isEqualTo(200);
        return r.json();
    }

    protected static List<JsonNode> list(JsonNode array) {
        List<JsonNode> out = new ArrayList<>();
        if (array != null) {
            array.forEach(out::add);
        }
        return out;
    }

    /**
     * Starts a reconciliation as operator1 (H30: 202 RUNNING), lets the background job run (the harness executor, no waiting) and
     * returns the last completed run (H31: {@code lastCompleted} of the latest state), which must be the started one.
     */
    protected JsonNode runReconciliation() {
        Api.Res start = Api.as("operator1").post("/api/reconciliation/runs", null);
        assertThat(start.status()).as("%s", start).isEqualTo(202);
        assertThat(start.at("/status").asString()).isEqualTo("RUNNING");
        assertThat(system.reconciliationJobs.runAll()).as("the job was queued").isEqualTo(1);
        Api.Res latest = Api.as("operator1").get("/api/reconciliation/runs/latest");
        assertThat(latest.status()).as("%s", latest).isEqualTo(200);
        assertThat(latest.at("/lastCompleted/id").asString()).as("%s", latest).isEqualTo(start.at("/id").asString());
        assertThat(latest.at("/lastCompleted/status").asString()).as("%s", latest).isEqualTo("COMPLETED");
        assertThat(latest.at("/currentAttempt").isNull()).as("nothing newer: %s", latest).isTrue();
        return latest.json().get("lastCompleted");
    }

    protected void pump() {
        system.pump();
    }

    protected void advance(Duration d) {
        system.advanceAndPump(d);
    }

    protected Instant now() {
        return system.clock.instant();
    }

    // ---- signed inbound messages (to test the webhook directly) -----------------------------------------

    protected Api.Res postInbound(String body, boolean validSignature) {
        String ts = Long.toString(now().getEpochSecond());
        String sig = validSignature ? sign(ts, body) : "sha256=" + "0".repeat(64);
        return Api.anonymous().withoutCsrf().post("/api/inbound/results", body,
                Map.of("X-Timestamp", ts, "X-Signature", sig));
    }

    protected static String resultMessage(UUID messageId, UUID operationKey, int sequence, String kind, String outcome) {
        return """
                {"messageId":"%s","operationKey":"%s","sequence":%d,"kind":"%s","outcome":%s,"resultCode":%s,"message":null,"producedAt":"%s"}"""
                .formatted(messageId, operationKey, sequence, kind,
                        outcome == null ? "null" : "\"" + outcome + "\"",
                        outcome == null ? "null" : "\"TEST-" + sequence + "\"",
                        Instant.parse("2026-12-21T09:00:00Z"));
    }

    protected static String sign(String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(TestSystem.HMAC_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return "sha256=" + HexFormat.of().formatHex(h);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
