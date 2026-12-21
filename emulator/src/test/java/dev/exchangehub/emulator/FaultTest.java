package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FaultTest extends EmulatorTest {

    @Test
    void faultsPersistAcrossRestartAndResetDisablesAll() {
        assertThat(emu.setFaults("unavailable", true, "loseResponseNext", 2, "rejectContentNext", 1,
                "duplicateDeliveryNext", 3, "resultDelayMs", 5000, "reorderNext", 1, "dropResultNext", 1,
                "rateLimitNext", 1, "executionDelayMs", 2500).status()).isEqualTo(200);
        emu.restart();
        Res f = emu.admin("GET", "/api/v1/admin/faults", null);
        assertThat(f.at("/unavailable").asBoolean()).isTrue();
        assertThat(f.at("/loseResponseNext").asInt()).isEqualTo(2);
        assertThat(f.at("/rejectContentNext").asInt()).isEqualTo(1);
        assertThat(f.at("/duplicateDeliveryNext").asInt()).isEqualTo(3);
        assertThat(f.at("/resultDelayMs").asInt()).isEqualTo(5000);
        assertThat(f.at("/reorderNext").asInt()).isEqualTo(1);
        assertThat(f.at("/dropResultNext").asInt()).isEqualTo(1);
        assertThat(f.at("/rateLimitNext").asInt()).isEqualTo(1);
        assertThat(f.at("/executionDelayMs").asInt()).isEqualTo(2500);
        Res r = emu.admin("POST", "/api/v1/admin/faults/reset", null);
        assertThat(r.at("/unavailable").asBoolean()).isFalse();
        assertThat(r.at("/rateLimitNext").asInt()).isZero();
    }

    @Test
    void unavailableAnswers503OnOperationEndpointsOnly() {
        emu.setFaults("unavailable", true);
        UUID key = UUID.randomUUID();
        Res s = emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(s.status()).isEqualTo(503);
        assertThat(s.header("content-type")).contains("application/problem+json");
        assertThat(emu.status(key).status()).isEqualTo(503);
        assertThat(emu.client("POST", "/api/v1/operations/status-batch", "{\"operationKeys\":[]}").status()).isEqualTo(503);
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).status()).isEqualTo(200);
        assertThat(emu.count("select count(*) from operations")).isZero();
    }

    @Test
    void rateLimitAnswers429WithRetryAfterFiveForTheNextRequestOnly() {
        emu.setFaults("rateLimitNext", 1);
        UUID key = UUID.randomUUID();
        Res r = emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(r.status()).isEqualTo(429);
        assertThat(r.header("retry-after")).isEqualTo("5");
        assertThat(emu.count("select count(*) from operations")).isZero();
        assertThat(emu.submit(key, "CONTRACT-001", "100.00").status()).isEqualTo(202);
    }

    @Test
    void rateLimitAlsoAppliesToStatusAndBatchWithTheContractResponse() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.setFaults("rateLimitNext", 2);
        Res status = emu.status(key);
        assertThat(status.status()).isEqualTo(429);
        assertThat(status.header("retry-after")).isEqualTo("5");
        assertThat(status.header("content-type")).contains("application/problem+json");
        assertThat(status.at("/code").asString()).isEqualTo("RATE_LIMITED");
        Res batch = emu.client("POST", "/api/v1/operations/status-batch", "{\"operationKeys\":[]}");
        assertThat(batch.status()).isEqualTo(429);
        assertThat(batch.header("retry-after")).isEqualTo("5");
        assertThat(batch.at("/code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(emu.status(key).status()).isEqualTo(200);
    }

    @Test
    void concurrentRequestsNeverConsumeACounterTwice() throws Exception {
        emu.setFaults("rateLimitNext", 3);
        int n = 20;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        var calls = new java.util.ArrayList<java.util.concurrent.Callable<Integer>>();
        for (int i = 0; i < n; i++) {
            calls.add(() -> emu.submit(UUID.randomUUID(), "CONTRACT-001", "1.00").status());
        }
        var statuses = new java.util.ArrayList<Integer>();
        for (var f : pool.invokeAll(calls)) {
            statuses.add(f.get());
        }
        pool.shutdown();
        assertThat(statuses).filteredOn(s -> s == 429).hasSize(3);
        assertThat(statuses).filteredOn(s -> s == 202).hasSize(n - 3);
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).at("/rateLimitNext").asInt()).isZero();
    }

    @Test
    void unknownSwitchOrInvalidValueIs400AndChangesNothing() {
        emu.setFaults("rateLimitNext", 4);
        Res typo = emu.admin("PUT", "/api/v1/admin/faults", "{\"dropResultNxt\": 1, \"rateLimitNext\": 0}");
        assertThat(typo.status()).as("%s", typo).isEqualTo(400);
        assertThat(typo.header("content-type")).contains("application/problem+json");
        assertThat(typo.at("/code").asString()).isEqualTo("BAD_REQUEST");
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "{\"rateLimitNext\": -1}").status()).isEqualTo(400);
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "{\"unavailable\": \"yes\"}").status()).isEqualTo(400);
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "{\"resultDelayMs\": \"5\"}").status()).isEqualTo(400);
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "[1]").status()).isEqualTo(400);
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "{bad").status()).isEqualTo(400);
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).at("/rateLimitNext").asInt()).as("unchanged").isEqualTo(4);
    }

    @Test
    void lostResponseDelaysTheAnswerAfterStoringAndExecutingSynchronously() {
        emu.setFaults("loseResponseNext", 1, "loseResponseDelayMs", 600, "executionDelayMs", 60_000);
        UUID key = UUID.randomUUID();
        long t0 = System.nanoTime();
        Res r = emu.submit(key, "CONTRACT-001", "100.00");
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(r.status()).isEqualTo(202);
        assertThat(ms).as("response delayed in real time").isGreaterThanOrEqualTo(550);
        assertThat(emu.executionCount(key)).as("executed synchronously despite the execution delay").isEqualTo(1);

        // the fault auto-disabled: deterministic checks instead of timing
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).at("/loseResponseNext").asInt()).isZero();
        UUID second = UUID.randomUUID();
        assertThat(emu.submit(second, "CONTRACT-002", "1.00").status()).isEqualTo(202);
        assertThat(emu.executionCount(second)).as("not executed synchronously").isZero();
    }

    @Test
    void aClientWithAShortReadTimeoutGivesUpButTheOperationIsExecuted() {
        emu.setFaults("loseResponseNext", 1, "loseResponseDelayMs", 800, "executionDelayMs", 60_000);
        UUID key = UUID.randomUUID();
        assertThat(emu.submitTimesOut(key, "CONTRACT-001", java.time.Duration.ofMillis(200))).isTrue();
        assertThat(emu.executionCount(key)).isEqualTo(1);
        assertThat(emu.status(key).at("/status").asString()).isEqualTo("COMPLETED");
    }
}
