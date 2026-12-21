package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.dispatch.DispatchFaultInjector;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D07: accepted tasks survive unavailability, restarts and crashes mid-send. S-D07-1..3. */
class DurabilityAcceptanceTest extends AcceptanceTest {

    @Test
    void sD07_1_taskSurvivesUnavailabilityAndAppRestart() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();

        system.restartApp();
        setFaults("unavailable", false);
        advance(Duration.ofMinutes(1));

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD07_2_crashAfterTheCallIsRecoveredViaLeaseExpiryAndStatusCheck() {
        system.dispatchFaults.crashAt(DispatchFaultInjector.Point.AFTER_CALL, 1);
        UUID id = createTask("CONTRACT-001");
        pump(); // submit reaches the emulator, then the app "crashes" before recording the outcome

        advance(Duration.ofSeconds(61)); // lease (60s) expired

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("COMPLETED");
        assertThat(list(d.at("/attempts"))).extracting(a -> a.get("trigger").asString()).contains("LEASE_EXPIRED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
        assertThat(emulator.submissions(id)).as("recovered by status check, not by a blind re-send").isEqualTo(1);
    }

    @Test
    void sD07_3_crashBeforeTheCallLeadsToNotFoundAndASingleSubmit() {
        system.dispatchFaults.crashAt(DispatchFaultInjector.Point.AFTER_CLAIM, 1);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(emulator.submissions(id)).isZero();

        advance(Duration.ofSeconds(61));

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.submissions(id)).isEqualTo(1);
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }
}
