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
    void lostResponseStoresAndExecutesSynchronouslyThenDelaysTheAnswer() {
        emu.setFaults("loseResponseNext", 1, "loseResponseDelayMs", 600, "executionDelayMs", 60_000);
        UUID key = UUID.randomUUID();
        long t0 = System.nanoTime();
        Res r = emu.submit(key, "CONTRACT-001", "100.00");
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(r.status()).isEqualTo(202);
        assertThat(ms).as("response delayed in real time").isGreaterThanOrEqualTo(550);
        assertThat(emu.executionCount(key)).as("executed synchronously despite the execution delay").isEqualTo(1);
        long t1 = System.nanoTime();
        assertThat(emu.submit(UUID.randomUUID(), "CONTRACT-002", "1").status()).isEqualTo(202);
        assertThat((System.nanoTime() - t1) / 1_000_000).as("fault auto-disabled").isLessThan(500);
    }
}
