package dev.exchangehub.emulator.common;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Whether the exactly-once guard is active. It always is, except in the test-only mode
 * {@code emulator.testing.disable-dedup=true}, which exists to prove that the independent execution sensor
 * (execution_log) reports a double execution (D08, H07). The mode is refused outside the {@code test} Spring
 * profile, is not in emulator.yml and appears in no API, so the demo cannot switch it on.
 */
@Component
public class Dedup {

    private final boolean enabled;

    public Dedup(EmulatorProperties props, Environment env) {
        boolean disable = props.testing().disableDedup();
        if (disable && !env.acceptsProfiles(Profiles.of("test"))) {
            throw new IllegalStateException(
                    "emulator.testing.disable-dedup is only allowed with the 'test' profile; refusing to start without the exactly-once guard");
        }
        this.enabled = !disable;
    }

    public boolean enabled() {
        return enabled;
    }
}
