package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D08: separate emulator with its own persisted state, fault API and independent counters. S-D08-1..3. */
class EmulatorAcceptanceTest extends AcceptanceTest {

    @Test
    void sD08_1_everyFaultIsSwitchableAndPersistsAcrossEmulatorRestart() {
        Map<String, Object> wanted = faults(
                "unavailable", true, "loseResponseNext", 2, "rejectContentNext", 1, "duplicateDeliveryNext", 3,
                "resultDelayMs", 5000, "reorderNext", 1, "dropResultNext", 1, "rateLimitNext", 1, "executionDelayMs", 2500);

        Api.Res set = emulator.setFaults(wanted);
        assertThat(set.status()).as("%s", set).isEqualTo(200);
        system.restartEmulator();
        JsonNode after = emulator.faults().json();

        wanted.forEach((k, v) -> assertThat(after.get(k).asString()).as(k).isEqualTo(String.valueOf(v)));
        assertThat(emulator.resetFaults().json().get("unavailable").asBoolean()).isFalse();
    }

    @Test
    void sD08_2_emulatorRestartBetweenAcceptAndExecutionLosesNothing() {
        setFaults("executionDelayMs", 60_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");

        system.restartEmulator();
        advance(Duration.ofMinutes(2));

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD08_3_emulatorApisRequireTheirTokens() {
        UUID key = UUID.randomUUID();
        Api.Res noClientToken = emulator.call("GET", "/api/v1/operations/" + key, null, Map.of("X-Attempt-Id", UUID.randomUUID().toString()));
        Api.Res noAdminToken = emulator.call("GET", "/api/v1/admin/faults", null, Map.of());
        Api.Res wrongAdminToken = emulator.call("GET", "/api/v1/admin/faults", null, Map.of("X-Admin-Token", "nope"));

        assertThat(noClientToken.status()).isEqualTo(401);
        assertThat(noAdminToken.status()).isEqualTo(401);
        assertThat(wrongAdminToken.status()).isEqualTo(401);
    }

    @Test
    void sD08_4_statsShowNoDoubleExecutions() {
        setFaults("loseResponseNext", 1, "duplicateDeliveryNext", 1);
        UUID a = createTask("CONTRACT-001");
        UUID b = createTask("CONTRACT-002");
        pump();

        JsonNode stats = emulator.stats().json();
        assertThat(stats.get("operations").asLong()).isEqualTo(2);
        assertThat(stats.get("executions").asLong()).isEqualTo(2);
        assertThat(stats.get("operationsExecutedMoreThanOnce").asLong()).isZero();
        assertThat(state(a)).isEqualTo("COMPLETED");
        assertThat(state(b)).isEqualTo("COMPLETED");
    }
}
