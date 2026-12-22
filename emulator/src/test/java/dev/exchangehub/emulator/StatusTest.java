package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StatusTest extends EmulatorTest {

    @Test
    void unknownKeyIs404() {
        Res r = emu.status(UUID.randomUUID());
        assertThat(r.status()).isEqualTo(404);
        assertThat(r.at("/code").asString()).isEqualTo("OPERATION_NOT_FOUND");
        assertThat(r.header("content-type")).contains("application/problem+json");
    }

    @Test
    void statusListsAttemptIdsInArrivalOrderAndLatestResult() {
        emu.setFaults("executionDelayMs", 60_000);
        UUID key = UUID.randomUUID();
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        UUID a3 = UUID.randomUUID();
        emu.submit(key, a1, "CONTRACT-001", "100.00");
        emu.status(key, a2);
        Res received = emu.status(key, a3);
        assertThat(received.status()).isEqualTo(200);
        assertThat(received.at("/status").asString()).isEqualTo("RECEIVED");
        assertThat(received.at("/executionCount").asInt()).isZero();
        assertThat(received.at("/attemptIds").size()).isEqualTo(3);
        assertThat(received.at("/attemptIds/0").asString()).isEqualTo(a1.toString());
        assertThat(received.at("/attemptIds/1").asString()).isEqualTo(a2.toString());
        assertThat(received.at("/attemptIds/2").asString()).isEqualTo(a3.toString());
        assertThat(received.at("/latestResult/kind").asString()).isEqualTo("PROGRESS");
        assertThat(received.at("/latestResult/sequence").asInt()).isEqualTo(1);

        emu.advanceAndPump(Duration.ofMinutes(2));
        Res done = emu.status(key);
        assertThat(done.at("/status").asString()).isEqualTo("COMPLETED");
        assertThat(done.at("/executionCount").asInt()).isEqualTo(1);
        assertThat(done.at("/latestResult/kind").asString()).isEqualTo("RESULT");
        assertThat(done.at("/latestResult/sequence").asInt()).isEqualTo(2);
        assertThat(done.at("/latestResult/outcome").asString()).isEqualTo("SUCCEEDED");
        assertThat(done.at("/latestResult/resultCode").asString()).startsWith("CERT-");
        assertThat(done.at("/attemptIds").size()).isEqualTo(4);
    }

    @Test
    void batchReturnsKnownAndUnknownKeysAndRejectsMoreThan500() {
        UUID known = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        emu.submit(known, "CONTRACT-001", "100.00");
        Res r = emu.client("POST", "/api/v1/operations/status-batch",
                "{\"operationKeys\":[\"%s\",\"%s\"]}".formatted(known, unknown));
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(r.at("/operations").size()).isEqualTo(1);
        assertThat(r.at("/operations/0/operationKey").asString()).isEqualTo(known.toString());
        assertThat(r.at("/unknown/0").asString()).isEqualTo(unknown.toString());

        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            keys.add("\"" + UUID.randomUUID() + "\"");
        }
        assertThat(emu.client("POST", "/api/v1/operations/status-batch",
                "{\"operationKeys\":[" + String.join(",", keys) + "]}").status()).isEqualTo(400);
    }
}
