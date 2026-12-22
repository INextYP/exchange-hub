package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.support.EmulatorTest;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RestartTest extends EmulatorTest {

    @Test
    void pendingExecutionSurvivesRestart() {
        emu.setFaults("executionDelayMs", 60_000);
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.restart();
        emu.advanceAndPump(Duration.ofMinutes(2));
        assertThat(emu.executionCount(key)).isEqualTo(1);
        assertThat(emu.status(key).at("/status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void pendingDeliverySurvivesRestartAndKeepsItsBackoff() {
        emu.setFaults("executionDelayMs", 60_000);
        emu.receiver.script(500);
        emu.submit(UUID.randomUUID(), "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.receiver.received()).hasSize(1);
        emu.restart();
        emu.pump();
        assertThat(emu.receiver.received()).as("backoff survives restart").hasSize(1);
        emu.advanceAndPump(Duration.ofSeconds(1));
        assertThat(emu.receiver.received()).hasSize(2);
    }

    @Test
    void operationsAndSubmissionsSurviveRestart() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        emu.restart();
        assertThat(emu.submit(key, "CONTRACT-001", "100.00").at("/duplicate").asBoolean()).isTrue();
        emu.pump();
        assertThat(emu.executionCount(key)).isEqualTo(1);
    }
}
