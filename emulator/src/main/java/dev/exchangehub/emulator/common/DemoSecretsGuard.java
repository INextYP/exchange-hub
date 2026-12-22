package dev.exchangehub.emulator.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Demo-only secrets (value contains {@code DEMO-ONLY}) are allowed in the {@code demo} and {@code test} profiles and
 * refused everywhere else (H08, spec §12). Empty and {@code change-me} values, equal tokens and a short HMAC secret
 * are refused in every profile by {@link EmulatorProperties}.
 */
@Component
class DemoSecretsGuard implements InitializingBean {

    private final EmulatorProperties props;
    private final Environment env;

    DemoSecretsGuard(EmulatorProperties props, Environment env) {
        this.props = props;
        this.env = env;
    }

    @Override
    public void afterPropertiesSet() {
        if (env.acceptsProfiles(Profiles.of("demo", "test"))) {
            return;
        }
        List<String> bad = new ArrayList<>();
        check(bad, props.clientToken(), "EMULATOR_CLIENT_TOKEN");
        check(bad, props.adminToken(), "EMULATOR_ADMIN_TOKEN");
        check(bad, props.hmacSecret(), "INBOUND_HMAC_SECRET");
        if (!bad.isEmpty()) {
            throw new IllegalStateException("Refusing to start: DEMO-ONLY secrets are allowed only in the 'demo' profile: "
                    + String.join(", ", bad));
        }
    }

    private static void check(List<String> bad, String value, String name) {
        if (value.toLowerCase(Locale.ROOT).contains("demo-only")) {
            bad.add(name);
        }
    }
}
