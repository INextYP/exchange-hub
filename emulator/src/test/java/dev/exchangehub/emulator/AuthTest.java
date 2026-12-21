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
    void tokenCheckCannotBeBypassedWithPathParametersOrEncoding() {
        UUID key = UUID.randomUUID();
        Map<String, String> none = Map.of();
        assertProblem(emu.call("GET", "/api/v1/admin;x/faults", null, none), "INVALID_ADMIN_TOKEN");
        assertProblem(emu.call("PUT", "/api/v1/%61dmin/faults", "{}", none), "INVALID_ADMIN_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/admin/faults;jsessionid=1", null, none), "INVALID_ADMIN_TOKEN");
        assertProblem(emu.call("POST", "/api/v1/operations;x", Emulator.submitBody(key, "CONTRACT-001", "1"), none),
                "INVALID_CLIENT_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/%6Fperations/" + key, null, none), "INVALID_CLIENT_TOKEN");
        assertProblem(emu.call("GET", "/api/v1/unknown", null, none), "INVALID_CLIENT_TOKEN"); // default deny
        assertThat(emu.count("select count(*) from operations")).isZero();
    }

    @Test
    void normalizedPathsStillWorkWithTheRightToken() {
        assertThat(emu.call("GET", "/api/v1/admin;x/faults", null, Map.of("X-Admin-Token", Emulator.ADMIN_TOKEN)).status())
                .isEqualTo(200);
        assertThat(emu.call("GET", "/actuator/health", null, Map.of()).status()).as("health needs no token").isEqualTo(200);
    }

    private void assertRefusesToStart(String client, String admin, String secret, String callback, String cause) {
        assertThatThrownBy(() -> emu.start(0, client, admin, secret, callback).close())
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(cause);
    }

    @Test
    void refusesToStartOnUnsafeConfiguration() {
        String cb = emu.receiver.url();
        assertRefusesToStart("", Emulator.ADMIN_TOKEN, Emulator.SECRET, cb, "EMULATOR_CLIENT_TOKEN");
        assertRefusesToStart(Emulator.CLIENT_TOKEN, "", Emulator.SECRET, cb, "EMULATOR_ADMIN_TOKEN");
        assertRefusesToStart(Emulator.CLIENT_TOKEN, Emulator.ADMIN_TOKEN, "too-short-secret", cb, "INBOUND_HMAC_SECRET");
        assertRefusesToStart(Emulator.CLIENT_TOKEN, Emulator.ADMIN_TOKEN, Emulator.SECRET, "", "EMULATOR_CALLBACK_URL");
        assertRefusesToStart("Change-Me", Emulator.ADMIN_TOKEN, Emulator.SECRET, cb, "placeholder");
        assertRefusesToStart(Emulator.CLIENT_TOKEN, "my-changeme-token", Emulator.SECRET, cb, "placeholder");
        assertRefusesToStart(Emulator.CLIENT_TOKEN, Emulator.ADMIN_TOKEN, "change-me-change-me-change-me-change-me", cb,
                "placeholder");
        assertRefusesToStart("same-token-for-both-apis", "same-token-for-both-apis", Emulator.SECRET, cb, "must differ");
    }
}
