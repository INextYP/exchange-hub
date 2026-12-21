package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.emulator.support.Emulator;
import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.Res;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuthTest extends EmulatorTest {

    private static void assertProblem(Res r, String code) {
        assertThat(r.status()).as("%s", r).isEqualTo(401);
        assertThat(r.header("content-type")).contains("application/problem+json");
        assertThat(r.at("/status").asInt()).isEqualTo(401);
        assertThat(r.at("/code").asString()).isEqualTo(code);
    }

    @Test
    void clientEndpointsRequireTheClientToken() {
        UUID key = UUID.randomUUID();
        String body = Emulator.submitBody(key, "CONTRACT-001", "100.00");
        Map<String, String> attempt = Map.of("X-Attempt-Id", UUID.randomUUID().toString());
        assertProblem(emu.call("POST", "/api/v1/operations", body, attempt), "INVALID_CLIENT_TOKEN");
        assertProblem(emu.call("POST", "/api/v1/operations", body,
                Map.of("X-Attempt-Id", UUID.randomUUID().toString(), "X-Client-Token", "wrong")), "INVALID_CLIENT_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/operations/" + key, null, attempt), "INVALID_CLIENT_TOKEN");
        assertProblem(emu.call("POST", "/api/v1/operations/status-batch", "{\"operationKeys\":[]}", attempt), "INVALID_CLIENT_TOKEN");
        assertThat(emu.count("select count(*) from operations")).as("nothing stored").isZero();
    }

    @Test
    void adminEndpointsRequireTheAdminTokenAndTheClientTokenDoesNotOpenThem() {
        assertProblem(emu.call("GET", "/api/v1/admin/faults", null, Map.of()), "INVALID_ADMIN_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/admin/faults", null, Map.of("X-Admin-Token", "wrong")), "INVALID_ADMIN_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/admin/faults", null, Map.of("X-Admin-Token", Emulator.CLIENT_TOKEN)),
                "INVALID_ADMIN_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/admin/faults", null, Map.of("X-Client-Token", Emulator.CLIENT_TOKEN)),
                "INVALID_ADMIN_TOKEN");
        assertThat(emu.admin("GET", "/api/v1/admin/faults", null).status()).isEqualTo(200);
    }

    @Test
    void refusesToStartWithEmptyTokensOrShortSecret() {
        assertThatThrownBy(() -> emu.start(0, "", Emulator.ADMIN_TOKEN, Emulator.SECRET).close()).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> emu.start(0, Emulator.CLIENT_TOKEN, "", Emulator.SECRET).close()).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> emu.start(0, Emulator.CLIENT_TOKEN, Emulator.ADMIN_TOKEN, "too-short-secret").close())
                .isInstanceOf(Exception.class);
    }
}
