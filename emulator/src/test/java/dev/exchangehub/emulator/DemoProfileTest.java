package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.emulator.support.Emulator;
import dev.exchangehub.emulator.support.EmulatorTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** H08: DEMO-ONLY secrets only in the demo profile, with a loud warning; refused everywhere else. */
@ExtendWith(OutputCaptureExtension.class)
class DemoProfileTest extends EmulatorTest {

    private static final String CLIENT = "DEMO-ONLY-emulator-client-token";
    private static final String ADMIN = "DEMO-ONLY-emulator-admin-token";
    private static final String HMAC = "DEMO-ONLY-hmac-secret-0123456789abcdef";

    @Test
    void demoProfileStartsWithDemoOnlySecretsAndWarnsLoudly(CapturedOutput output) {
        emu.start(0, CLIENT, ADMIN, HMAC, emu.receiver.url(), "--spring.profiles.active=demo").close();

        assertThat(output.getAll()).contains("DEMO MODE: demo secrets and demo users").contains("not for production use");
    }

    @Test
    void withoutTheDemoProfileDemoOnlySecretsAreRefused() {
        assertThatThrownBy(() -> emu.start(0, CLIENT, ADMIN, HMAC, emu.receiver.url()).close())
                .rootCause().isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEMO-ONLY").hasMessageContaining("'demo' profile").hasMessageContaining("EMULATOR_CLIENT_TOKEN");
        assertThatThrownBy(() -> emu.start(0, CLIENT, ADMIN, HMAC, emu.receiver.url(), "--spring.profiles.active=prod").close())
                .rootCause().hasMessageContaining("DEMO-ONLY");
    }

    @Test
    void theOtherChecksStillApplyInTheDemoProfile() {
        assertThatThrownBy(() -> emu.start(0, CLIENT, CLIENT, HMAC, emu.receiver.url(), "--spring.profiles.active=demo").close())
                .rootCause().hasMessageContaining("must differ");
        assertThatThrownBy(() -> emu.start(0, CLIENT, ADMIN, "DEMO-ONLY-short", emu.receiver.url(), "--spring.profiles.active=demo").close())
                .rootCause().hasMessageContaining("at least 32");
        assertThatThrownBy(() -> emu.start(0, "", ADMIN, HMAC, emu.receiver.url(), "--spring.profiles.active=demo").close())
                .rootCause().hasMessageContaining("EMULATOR_CLIENT_TOKEN");
    }
}
