package dev.exchangehub.app.common;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Fail-fast on secrets (spec §12): outside the {@code test} profile the application refuses to start when
 * {@code INBOUND_HMAC_SECRET}, {@code EMULATOR_CLIENT_TOKEN} or {@code EMULATOR_ADMIN_TOKEN} is empty or an example value.
 */
@Configuration(proxyBeanMethods = false)
public class SecretsGuard implements InitializingBean {

    static final List<String[]> REQUIRED = List.of(
            new String[] {"exchange-hub.inbound.hmac-secret", "INBOUND_HMAC_SECRET"},
            new String[] {"exchange-hub.emulator.client-token", "EMULATOR_CLIENT_TOKEN"},
            new String[] {"exchange-hub.emulator.admin-token", "EMULATOR_ADMIN_TOKEN"});

    private final Environment env;

    public SecretsGuard(Environment env) {
        this.env = env;
    }

    @Override
    public void afterPropertiesSet() {
        verify(env);
    }

    /** @throws IllegalStateException naming the offending variables (never their values) */
    public static void verify(Environment env) {
        if (env.acceptsProfiles(Profiles.of("test"))) {
            return;
        }
        List<String> bad = new ArrayList<>();
        for (String[] r : REQUIRED) {
            String v = env.getProperty(r[0]);
            if (v == null || v.isBlank() || v.toLowerCase().contains("change-me")) {
                bad.add(r[1]);
            }
        }
        if (!bad.isEmpty()) {
            throw new IllegalStateException("Refusing to start: secrets are empty or example values (change-me): " + String.join(", ", bad));
        }
    }
}
