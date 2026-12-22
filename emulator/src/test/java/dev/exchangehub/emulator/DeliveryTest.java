package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.emulator.support.CallbackReceiver.Received;
import dev.exchangehub.emulator.support.Emulator;
import dev.exchangehub.emulator.support.EmulatorTest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class DeliveryTest extends EmulatorTest {

    private static JsonNode body(Received r) {
        return Emulator.JSON.readTree(r.body());
    }

    @Test
    void deliversProgressThenResultWithVerifiableSignature() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();

        List<Received> got = emu.receiver.received();
        assertThat(got).hasSize(2);
        assertThat(body(got.get(0)).get("kind").asString()).isEqualTo("PROGRESS");
        assertThat(body(got.get(0)).get("sequence").asInt()).isEqualTo(1);
        assertThat(body(got.get(1)).get("kind").asString()).isEqualTo("RESULT");
        assertThat(body(got.get(1)).get("sequence").asInt()).isEqualTo(2);
        assertThat(body(got.get(1)).get("outcome").asString()).isEqualTo("SUCCEEDED");
        assertThat(body(got.get(1)).get("operationKey").asString()).isEqualTo(key.toString());
        for (Received r : got) {
            String ts = r.header("x-timestamp");
            assertThat(ts).isEqualTo(Long.toString(emu.clock.instant().getEpochSecond()));
            assertThat(r.header("x-signature")).isEqualTo(Emulator.sign(ts, r.body()));
            assertThat(r.header("content-type")).contains("application/json");
        }
        assertThat(emu.count("select count(*) from outbound_messages where state = 'DELIVERED'")).isEqualTo(2);
    }

    @Test
    void redeliversOn5xxWithDoublingPauseCappedAndSignsEveryAttemptAnew() {
        emu.setFaults("executionDelayMs", 600_000); // only PROGRESS in play
        emu.receiver.script(500, 500, 500, 500, 500, 500, 500, 500);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.receiver.received()).hasSize(1);
        long[] pausesSeconds = {1, 2, 4, 8, 16, 30, 30};
        for (int i = 0; i < pausesSeconds.length; i++) {
            emu.advanceAndPump(Duration.ofSeconds(pausesSeconds[i] - 1));
            assertThat(emu.receiver.received()).as("not due before pause %d", i).hasSize(i + 1);
            emu.advanceAndPump(Duration.ofSeconds(1));
            assertThat(emu.receiver.received()).as("attempt after pause %d", i).hasSize(i + 2);
        }
        List<Received> all = emu.receiver.received();
        for (Received r : all) {
            assertThat(r.header("x-signature")).isEqualTo(Emulator.sign(r.header("x-timestamp"), r.body()));
        }
        assertThat(all.stream().map(r -> r.header("x-timestamp")).distinct().count()).as("fresh timestamp per attempt")
                .isEqualTo(all.size());
        assertThat(all.stream().map(r -> body(r).get("messageId").asString()).distinct().count()).isEqualTo(1);
    }

    @Test
    void unauthorizedFromReceiverStopsRedeliveryOfThatMessage() {
        emu.setFaults("executionDelayMs", 60_000);
        emu.receiver.script(401);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        emu.advanceAndPump(Duration.ofSeconds(30));
        assertThat(emu.receiver.received()).hasSize(1);
        assertThat(emu.count("select count(*) from outbound_messages where state = 'REJECTED'")).isEqualTo(1);
    }

    @Test
    void failedAttemptKeepsMessagePendingAndCountsAttempts() {
        emu.setFaults("executionDelayMs", 60_000);
        emu.receiver.script(503);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.count("select attempts from outbound_messages")).isEqualTo(1);
        assertThat(emu.count("select count(*) from outbound_messages where state = 'PENDING'")).isEqualTo(1);
        emu.advanceAndPump(Duration.ofSeconds(1));
        assertThat(emu.count("select count(*) from outbound_messages where state = 'DELIVERED'")).isEqualTo(1);
    }

    @Test
    void duplicateDeliveryRepeatsTheSameMessage() {
        emu.setFaults("duplicateDeliveryNext", 1);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        List<String> results = emu.receiver.received().stream()
                .filter(r -> "RESULT".equals(body(r).get("kind").asString())).map(Received::body).toList();
        assertThat(results).hasSize(2);
        assertThat(results.get(0)).isEqualTo(results.get(1));
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).at("/duplicateDeliveryNext").asInt()).isZero();
    }

    @Test
    void reorderDeliversResultBeforeProgress() {
        emu.setFaults("reorderNext", 1);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        List<Received> got = emu.receiver.received();
        assertThat(got).hasSize(2);
        assertThat(body(got.get(0)).get("kind").asString()).isEqualTo("RESULT");
        assertThat(body(got.get(1)).get("kind").asString()).isEqualTo("PROGRESS");
    }

    @Test
    void droppedResultIsRecordedNeverDeliveredButVisibleInStatus() {
        emu.setFaults("dropResultNext", 1);
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        emu.advanceAndPump(Duration.ofHours(1));
        assertThat(emu.receiver.received()).hasSize(1); // PROGRESS only
        var st = emu.status(key);
        assertThat(st.at("/status").asString()).isEqualTo("COMPLETED");
        assertThat(st.at("/latestResult/kind").asString()).isEqualTo("RESULT");
    }

    @Test
    void resultDelayPostponesTheResultOnly() {
        emu.setFaults("resultDelayMs", 5000);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.receiver.received()).hasSize(1);
        emu.advanceAndPump(Duration.ofSeconds(4));
        assertThat(emu.receiver.received()).hasSize(1);
        emu.advanceAndPump(Duration.ofSeconds(1));
        assertThat(emu.receiver.received()).hasSize(2);
    }

    @Test
    void injectedGarbageIsSignedNotJsonAndLabelledJson() {
        assertThat(emu.admin("POST", "/api/v1/admin/inject/garbage", null).status()).isEqualTo(202);
        emu.pump();
        List<Received> got = emu.receiver.received();
        assertThat(got).hasSize(1);
        Received r = got.getFirst();
        assertThat(r.header("content-type")).contains("application/json");
        assertThat(r.header("x-signature")).isEqualTo(Emulator.sign(r.header("x-timestamp"), r.body()));
        assertThatThrownBy(() -> Emulator.JSON.readTree(r.body())).isInstanceOf(RuntimeException.class);
    }

    @Test
    void reorderIsDecidedAtAcceptanceEvenWhenProgressWouldBeDeliveredBeforeExecution() {
        emu.setFaults("reorderNext", 1, "executionDelayMs", 5000);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).at("/reorderNext").asInt())
                .as("consumed at acceptance").isZero();
        emu.pump(); // a scheduler pass before execution: PROGRESS must be held, not delivered
        assertThat(emu.receiver.received()).isEmpty();

        emu.advanceAndPump(Duration.ofSeconds(5));
        List<Received> got = emu.receiver.received();
        assertThat(got).hasSize(2);
        assertThat(body(got.get(0)).get("kind").asString()).isEqualTo("RESULT");
        assertThat(body(got.get(1)).get("kind").asString()).isEqualTo("PROGRESS");

        // the next operation is not reordered
        emu.receiver.reset();
        emu.submit(UUID.randomUUID(), "CONTRACT-002", "100.00");
        emu.pump();
        assertThat(emu.receiver.received().stream().map(r -> body(r).get("kind").asString()).toList())
                .containsExactly("PROGRESS");
    }

    @Test
    void heldProgressIsReleasedEvenWhenTheResultIsDropped() {
        emu.setFaults("reorderNext", 1, "dropResultNext", 1);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        emu.advanceAndPump(Duration.ofSeconds(1));
        assertThat(emu.receiver.received().stream().map(r -> body(r).get("kind").asString()).toList())
                .containsExactly("PROGRESS");
    }

    @Test
    void timeoutAndRateLimitAnswersAreRetriedButOtherClientErrorsStop() {
        emu.setFaults("executionDelayMs", 100_000_000);
        emu.receiver.script(408, 429, 400);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();                                    // 408 → retry in 1 s
        assertThat(emu.count("select count(*) from outbound_messages where state = 'PENDING'")).isEqualTo(1);
        emu.advanceAndPump(Duration.ofSeconds(1));     // 429 → retry in 2 s
        assertThat(emu.count("select count(*) from outbound_messages where state = 'PENDING'")).isEqualTo(1);
        emu.advanceAndPump(Duration.ofSeconds(2));     // 400 → permanent
        assertThat(emu.receiver.received()).hasSize(3);
        assertThat(emu.count("select count(*) from outbound_messages where state = 'REJECTED'")).isEqualTo(1);
        emu.advanceAndPump(Duration.ofHours(1));
        assertThat(emu.receiver.received()).hasSize(3);
    }

    @Test
    void anAttemptInFlightAtRestartIsRetriedAfterTheLease() throws Exception {
        emu.setFaults("executionDelayMs", 600_000);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        var worker = emu.context().getBean(dev.exchangehub.emulator.delivery.DeliveryWorker.class);
        var hold = emu.receiver.holdNext();
        Thread t = new Thread(() -> {
            try {
                worker.runOnce();
            } catch (RuntimeException crash) {
                // the emulator "crashes" while the call is in flight
            }
        });
        t.start();
        assertThat(hold.awaitArrival()).isTrue();
        assertThat(worker.runOnce()).as("claimed: nobody else delivers it meanwhile").isZero();

        emu.restart();                // the process dies with the HTTP call in flight
        hold.release();
        t.join();
        assertThat(emu.receiver.received()).hasSize(1);
        assertThat(emu.count("select count(*) from outbound_messages where state = 'PENDING'")).isEqualTo(1);

        emu.pump();                   // lease not expired yet
        assertThat(emu.receiver.received()).hasSize(1);
        emu.advanceAndPump(Duration.ofSeconds(30));
        List<Received> got = emu.receiver.received();
        assertThat(got).hasSize(2);
        assertThat(body(got.get(0)).get("messageId").asString()).isEqualTo(body(got.get(1)).get("messageId").asString());
        assertThat(emu.count("select count(*) from outbound_messages where state = 'DELIVERED'")).isEqualTo(1);
    }
}
