package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.support.Emulator;
import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Framework-level errors stay 404/405 Problem Details; only genuinely unexpected failures are 500. */
class ErrorHandlingTest extends EmulatorTest {

    private static final Map<String, String> CLIENT = Map.of("X-Client-Token", Emulator.CLIENT_TOKEN);
    private static final Map<String, String> ADMIN = Map.of("X-Admin-Token", Emulator.ADMIN_TOKEN);

    private static void assertProblem(Res r, int status, String code) {
        assertThat(r.status()).as("%s", r).isEqualTo(status);
        assertThat(r.header("content-type")).contains("application/problem+json");
        assertThat(r.at("/status").asInt()).isEqualTo(status);
        assertThat(r.at("/code").asString()).isEqualTo(code);
    }

    @Test
    void unknownPathIs404ProblemDetails() {
        assertProblem(emu.call("GET", "/api/v1/nothing-here", null, CLIENT), 404, "NOT_FOUND");
        assertProblem(emu.call("GET", "/api/v1/admin/nothing-here", null, ADMIN), 404, "NOT_FOUND");
    }

    @Test
    void wrongMethodIs405ProblemDetails() {
        assertProblem(emu.call("GET", "/api/v1/operations", null, CLIENT), 405, "METHOD_NOT_ALLOWED");
        assertProblem(emu.call("PUT", "/api/v1/operations/" + UUID.randomUUID(), "{}", CLIENT), 405, "METHOD_NOT_ALLOWED");
        assertProblem(emu.call("POST", "/api/v1/admin/stats", null, ADMIN), 405, "METHOD_NOT_ALLOWED");
    }

    @Test
    void malformedKeyInPathIs400() {
        assertProblem(emu.call("GET", "/api/v1/operations/not-a-uuid", null,
                Map.of("X-Client-Token", Emulator.CLIENT_TOKEN, "X-Attempt-Id", UUID.randomUUID().toString())), 400, "BAD_REQUEST");
    }
}
