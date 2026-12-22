package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.emulator.support.Emulator;
import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * D08: the execution counter is an independent sensor (append-only execution_log), not the dedup guard. The test-only
 * mode without the guard proves the sensor reports a double execution (spec 6.2, H07).
 */
class SensorTest extends EmulatorTest {

    private Res executions(UUID key) {
        return emu.admin("GET", "/api/v1/admin/operations/" + key + "/executions", null);
    }

    private Res stats() {
        return emu.admin("GET", "/api/v1/admin/stats", null);
    }

    @Test
    void withoutTheGuardARepeatedSubmitExecutesTwiceAndTheSensorSeesIt() {
        emu.restartWith("--spring.profiles.active=test", "--emulator.testing.disable-dedup=true");
        emu.setFaults();
        UUID key = UUID.randomUUID();
        assertThat(emu.submit(key, "CONTRACT-001", "100.00").status()).isEqualTo(202);
        emu.pump();
        assertThat(emu.submit(key, "CONTRACT-001", "100.00").status()).isEqualTo(200);
        emu.pump();

        assertThat(executions(key).at("/executionCount").asInt()).isEqualTo(2);
        assertThat(stats().at("/operationsExecutedMoreThanOnce").asInt()).isEqualTo(1);
        assertThat(stats().at("/executions").asInt()).isEqualTo(2);
        assertThat(emu.count("select count(*) from outbound_messages where operation_key = ? and kind = 'RESULT'", key))
                .isEqualTo(2);
        assertThat(executions(key).at("/duplicatesSuppressed").asInt()).as("nothing was suppressed").isZero();
    }

    @Test
    void withTheGuardTheSameStepsExecuteOnceAndTheRepeatIsCountedAsSuppressed() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();

        Res e = executions(key);
        assertThat(e.at("/executionCount").asInt()).isEqualTo(1);
        assertThat(e.at("/duplicatesSuppressed").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(stats().at("/operationsExecutedMoreThanOnce").asInt()).isZero();
        assertThat(stats().at("/duplicatesSuppressed").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(emu.count("select count(*) from outbound_messages where operation_key = ? and kind = 'RESULT'", key))
                .isEqualTo(1);
    }

    @Test
    void lostResponseThenResubmitExecutesOnceAndCountsTheCutOffRepeat() {
        emu.setFaults("loseResponseNext", 1, "loseResponseDelayMs", 10);
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(executions(key).at("/executionCount").asInt()).isEqualTo(1);
        assertThat(executions(key).at("/duplicatesSuppressed").asInt()).isZero();

        Res again = emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(again.status()).isEqualTo(200);
        emu.pump();

        Res e = executions(key);
        assertThat(e.at("/executionCount").asInt()).isEqualTo(1);
        assertThat(e.at("/duplicatesSuppressed").asInt()).isEqualTo(1);
        assertThat(e.at("/submissions").asInt()).isEqualTo(2);
    }

    @Test
    void anExecutionAttemptStoppedByTheGuardIsCounted() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        emu.setFaults("loseResponseNext", 1, "loseResponseDelayMs", 10);
        emu.submit(key, "CONTRACT-001", "100.00"); // duplicate + synchronous execution attempt on an executed operation
        Res e = executions(key);
        assertThat(e.at("/executionCount").asInt()).isEqualTo(1);
        assertThat(e.at("/duplicatesSuppressed").asInt()).isEqualTo(2); // the duplicate submit and the stopped attempt
    }

    @Test
    void statusAndBatchRequestsAreCountedPerKnownKey() {
        UUID key = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(executions(key).at("/statusRequests").asInt()).isZero();
        emu.status(key);
        emu.status(key);
        emu.status(unknown);
        emu.client("POST", "/api/v1/operations/status-batch", "{\"operationKeys\":[\"%s\",\"%s\"]}".formatted(key, unknown));
        assertThat(executions(key).at("/statusRequests").asInt()).isEqualTo(3);
        Res none = executions(unknown);
        assertThat(none.status()).isEqualTo(200);
        assertThat(none.at("/statusRequests").asInt()).isZero();
        assertThat(none.at("/duplicatesSuppressed").asInt()).isZero();
        assertThat(none.at("/executionCount").asInt()).isZero();
    }

    @Test
    void concurrentSubmitsCountEveryCutOffRepeatExactlyOnce() throws Exception {
        UUID key = UUID.randomUUID();
        int n = 10;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        var calls = new java.util.ArrayList<java.util.concurrent.Callable<Integer>>();
        for (int i = 0; i < n; i++) {
            calls.add(() -> emu.submit(key, "CONTRACT-001", "100.00").status());
        }
        for (var f : pool.invokeAll(calls)) {
            f.get();
        }
        pool.shutdown();
        emu.pump();
        assertThat(executions(key).at("/duplicatesSuppressed").asInt()).isEqualTo(n - 1);
        assertThat(executions(key).at("/executionCount").asInt()).isEqualTo(1);
    }

    @Test
    void disableDedupWithoutTheTestProfileRefusesToStart() {
        assertThatThrownBy(() -> emu.start(0, Emulator.CLIENT_TOKEN, Emulator.ADMIN_TOKEN, Emulator.SECRET,
                emu.receiver.url(), "--emulator.testing.disable-dedup=true").close())
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("disable-dedup")
                .hasMessageContaining("'test' profile");
    }

    @Test
    void theSwitchIsInvisibleInTheApis() {
        emu.restartWith("--spring.profiles.active=test", "--emulator.testing.disable-dedup=true");
        emu.setFaults();
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        List<Res> bodies = List.of(
                emu.admin("GET", "/api/v1/admin/faults", null),
                emu.admin("PUT", "/api/v1/admin/faults", "{}"),
                emu.admin("POST", "/api/v1/admin/faults/reset", null),
                stats(),
                executions(key),
                emu.call("GET", "/actuator/health", null, java.util.Map.of()),
                emu.call("GET", "/actuator/info", null, java.util.Map.of()));
        for (Res r : bodies) {
            assertThat(r.body().toLowerCase()).as("%s", r.body()).doesNotContain("dedup").doesNotContain("testing");
        }
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "{\"disableDedup\": true}").status())
                .as("cannot be switched through the fault API").isEqualTo(400);
        assertThat(emu.admin("PUT", "/api/v1/admin/faults", "{\"testing\": {\"disableDedup\": true}}").status()).isEqualTo(400);
    }
}
