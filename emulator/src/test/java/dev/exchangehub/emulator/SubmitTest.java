package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.support.Emulator;
import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class SubmitTest extends EmulatorTest {

    @Test
    void firstSubmitIs202ThenDuplicateIs200AndNeverExecutesTwice() {
        UUID key = UUID.randomUUID();
        Res first = emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(first.status()).as("%s", first).isEqualTo(202);
        assertThat(first.at("/duplicate").asBoolean()).isFalse();
        assertThat(first.at("/status").asString()).isEqualTo("RECEIVED");
        emu.pump();
        Res again = emu.submit(key, "CONTRACT-001", "100.00");
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.at("/duplicate").asBoolean()).isTrue();
        assertThat(again.at("/receivedAt").asString()).isEqualTo(first.at("/receivedAt").asString());
        emu.pump();
        assertThat(emu.executionCount(key)).isEqualTo(1);
        assertThat(emu.status(key).at("/submissions").asInt()).isEqualTo(2);
    }

    @Test
    void concurrentSubmitsOfOneKeyExecuteOnce() throws Exception {
        UUID key = UUID.randomUUID();
        int n = 12;
        var pool = Executors.newFixedThreadPool(n);
        List<Callable<Res>> calls = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            calls.add(() -> emu.submit(key, "CONTRACT-001", "100.00"));
        }
        List<Integer> statuses = new ArrayList<>();
        for (Future<Res> f : pool.invokeAll(calls)) {
            statuses.add(f.get().status());
        }
        pool.shutdown();
        assertThat(statuses).filteredOn(s -> s == 202).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 200).hasSize(n - 1);
        emu.pump();
        assertThat(emu.executionCount(key)).isEqualTo(1);
        assertThat(emu.count("select count(*) from operations")).isEqualTo(1);
        assertThat(emu.count("select submissions from operations")).isEqualTo(n);
    }

    @Test
    void sameKeyWithDifferentPayloadIs409() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        Res r = emu.submit(key, "CONTRACT-001", "200.00");
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.header("content-type")).contains("application/problem+json");
        assertThat(r.at("/code").asString()).isEqualTo("OPERATION_KEY_CONFLICT");
        emu.pump();
        assertThat(emu.executionCount(key)).isEqualTo(1);
    }

    @Test
    void contentRejectionByReferenceStoresNothing() {
        UUID key = UUID.randomUUID();
        Res r = emu.submit(key, "REJECT-1", "100.00");
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.at("/code").asString()).isEqualTo("CONTENT_REJECTED");
        assertNothingStored(key);
    }

    @Test
    void contentRejectionByFaultStoresNothingAndAutoDisables() {
        emu.setFaults("rejectContentNext", 1);
        UUID key = UUID.randomUUID();
        assertThat(emu.submit(key, "CONTRACT-001", "100.00").status()).isEqualTo(422);
        assertNothingStored(key);
        assertThat(emu.submit(key, "CONTRACT-001", "100.00").status()).isEqualTo(202);
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).at("/rejectContentNext").asInt()).isZero();
    }

    private void assertNothingStored(UUID key) {
        assertThat(emu.count("select count(*) from operations")).isZero();
        assertThat(emu.count("select count(*) from outbound_messages")).isZero();
        assertThat(emu.count("select count(*) from execution_queue")).isZero();
        Res e = emu.admin("GET", "/api/v1/admin/operations/" + key + "/executions", null);
        assertThat(e.status()).isEqualTo(200);
        assertThat(e.at("/submissions").asInt()).isZero();
        assertThat(e.at("/executionCount").asInt()).isZero();
    }

    @Test
    void malformedRequestsAre400() {
        Map<String, String> h = Map.of("X-Client-Token", Emulator.CLIENT_TOKEN, "X-Attempt-Id", UUID.randomUUID().toString());
        assertThat(emu.call("POST", "/api/v1/operations", "{not json", h).status()).isEqualTo(400);
        assertThat(emu.call("POST", "/api/v1/operations", "{}", h).status()).isEqualTo(400);
        UUID key = UUID.randomUUID();
        assertThat(emu.submit(key, "x", "100.00").status()).as("reference pattern").isEqualTo(400);
        assertThat(emu.submit(key, "CONTRACT-001", "abc").status()).as("amount pattern").isEqualTo(400);
        assertThat(emu.submit(key, "CONTRACT-001", "10000001").status()).as("amount maximum").isEqualTo(400);
        // attemptId in the body must equal the header
        assertThat(emu.call("POST", "/api/v1/operations", Emulator.submitBody(key, "CONTRACT-001", "1"), h).status()).isEqualTo(400);
        assertThat(emu.call("POST", "/api/v1/operations", Emulator.submitBody(key, UUID.randomUUID(), "CONTRACT-001", "1"),
                Map.of("X-Client-Token", Emulator.CLIENT_TOKEN)).status()).as("missing attempt header").isEqualTo(400);
        assertThat(emu.count("select count(*) from operations")).isZero();
    }

    @Test
    void conflictDoesNotRecordTheAttempt() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        long before = emu.count("select count(*) from operation_attempts where operation_key = ?", key);
        UUID conflictAttempt = UUID.randomUUID();
        assertThat(emu.submit(key, conflictAttempt, "CONTRACT-001", "200.00").status()).isEqualTo(409);
        assertThat(emu.count("select count(*) from operation_attempts where operation_key = ?", key)).isEqualTo(before);
        assertThat(emu.count("select count(*) from operation_attempts where attempt_id = ?", conflictAttempt)).isZero();
        assertThat(emu.count("select submissions from operations where operation_key = ?", key)).isEqualTo(1);
    }
}
