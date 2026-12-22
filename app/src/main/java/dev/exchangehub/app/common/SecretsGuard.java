package dev.exchangehub.app.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Fail-fast on secrets (spec §12, H08). Outside the {@code test} and {@code demo} profiles the application refuses to
 * start when {@code INBOUND_HMAC_SECRET}, {@code EMULATOR_CLIENT_TOKEN} or {@code EMULATOR_ADMIN_TOKEN} is empty,
 * contains {@code change-me} / {@code changeme} or contains {@code DEMO-ONLY}. In the {@code demo} profile the secret
 * only has to be non-empty and {@code DEMO-ONLY} values are allowed.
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
        boolean demo = env.acceptsProfiles(Profiles.of("demo"));
        List<String> empty = new ArrayList<>();
        List<String> unsafe = new ArrayList<>();
        for (String[] r : REQUIRED) {
            String v = env.getProperty(r[0]);
            if (v == null || v.isBlank()) {
                empty.add(r[1]);
                continue;
            }
            String lower = v.toLowerCase(Locale.ROOT);
            if (!demo && (lower.contains("change-me") || lower.contains("changeme") || lower.contains("demo-only"))) {
                unsafe.add(r[1]);
            }
        }
        if (!empty.isEmpty() || !unsafe.isEmpty()) {
            StringBuilder m = new StringBuilder("Refusing to start:");
            if (!empty.isEmpty()) {
                m.append(" secrets are empty: ").append(String.join(", ", empty)).append('.');
            }
            if (!unsafe.isEmpty()) {
                m.append(" secrets are example or DEMO-ONLY values (allowed only in the 'demo' profile): ")
                        .append(String.join(", ", unsafe)).append('.');
            }
            throw new IllegalStateException(m.toString());
        }
    }
}
