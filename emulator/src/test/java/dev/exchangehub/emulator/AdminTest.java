package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminTest extends EmulatorTest {

    @Test
    void executionCounterForUnknownKeyIs200WithZeros() {
        Res r = emu.admin("GET", "/api/v1/admin/operations/" + UUID.randomUUID() + "/executions", null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.at("/executionCount").asInt()).isZero();
        assertThat(r.at("/submissions").asInt()).isZero();
    }

    @Test
    void statsCountOperationsExecutionsAndDuplicates() {
        UUID a = UUID.randomUUID();
        emu.submit(a, "CONTRACT-001", "100.00");
        emu.submit(a, "CONTRACT-001", "100.00");
        emu.submit(UUID.randomUUID(), "CONTRACT-002", "100.00");
        emu.pump();
        Res s = emu.admin("GET", "/api/v1/admin/stats", null);
        assertThat(s.at("/operations").asInt()).isEqualTo(2);
        assertThat(s.at("/executions").asInt()).isEqualTo(2);
        assertThat(s.at("/operationsExecutedMoreThanOnce").asInt()).isZero();
        assertThat(s.at("/submissions").asInt()).isEqualTo(3);
        assertThat(s.at("/duplicateSubmissions").asInt()).isEqualTo(1);
    }

    @Test
    void forgetRemovesOperationButKeepsExecutionHistory() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.admin("DELETE", "/api/v1/admin/operations/" + key, null).status()).isEqualTo(204);
        assertThat(emu.status(key).status()).isEqualTo(404);
        assertThat(emu.executionCount(key)).isEqualTo(1);
        assertThat(emu.admin("DELETE", "/api/v1/admin/operations/" + key, null).status()).isEqualTo(404);
        // a re-submit of the forgotten key never executes a second time
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.executionCount(key)).isEqualTo(1);
    }

    @Test
    void forgetCancelsPendingExecutionAndDelivery() {
        emu.setFaults("executionDelayMs", 60_000);
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        emu.receiver.reset();
        emu.admin("DELETE", "/api/v1/admin/operations/" + key, null);
        emu.advanceAndPump(Duration.ofMinutes(5));
        assertThat(emu.executionCount(key)).isZero();
        assertThat(emu.receiver.received()).isEmpty();
    }

    @Test
    void seedDoesNotDeliverCompletedOnesAndQueuesReceivedOnesForExecution() {
        UUID done = UUID.randomUUID();
        UUID open = UUID.randomUUID();
        String body = """
                {"operations":[
                 {"operationKey":"%s","operationType":"ISSUE_CERTIFICATE","payload":{"reference":"SEED-001","amount":"10.00"},
                  "status":"COMPLETED","receivedAt":"2026-12-20T09:00:00Z","executedAt":"2026-12-20T09:00:05Z","resultCode":"CERT-000001"},
                 {"operationKey":"%s","operationType":"UPDATE_ADDRESS","payload":{"reference":"SEED-002"},
                  "status":"RECEIVED","receivedAt":"2026-12-20T09:00:00Z"}]}""".formatted(done, open);
        Res r = emu.admin("POST", "/api/v1/admin/seed", body);
        assertThat(r.status()).as("%s", r).isEqualTo(201);
        assertThat(r.at("/created").asInt()).isEqualTo(2);
        emu.pump();
        // the completed one is never delivered; the RECEIVED one is executed and its RESULT delivered (PROGRESS is seeded as delivered)
        assertThat(emu.receiver.received()).hasSize(1);
        assertThat(emu.receiver.received().getFirst().body()).contains("\"kind\":\"RESULT\"").contains(open.toString());
        assertThat(emu.status(done).at("/status").asString()).isEqualTo("COMPLETED");
        assertThat(emu.status(done).at("/executionCount").asInt()).isEqualTo(1);
        assertThat(emu.status(done).at("/latestResult/resultCode").asString()).isEqualTo("CERT-000001");
        assertThat(emu.status(open).at("/status").asString()).isEqualTo("COMPLETED");
        assertThat(emu.executionCount(open)).isEqualTo(1);
    }
}
