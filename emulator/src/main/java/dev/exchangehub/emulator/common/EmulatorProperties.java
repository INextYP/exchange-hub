package dev.exchangehub.emulator.common;

import java.time.Duration;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Emulator configuration ({@code emulator.*}). Fail-fast (spec 12): empty or placeholder ({@code change-me}) tokens
 * and secret, an HMAC secret shorter than 32 characters, an empty callback URL and equal client/admin tokens make
 * the application refuse to start.
 */
@ConfigurationProperties("emulator")
public record EmulatorProperties(
        String clientToken,
        String adminToken,
        String callbackUrl,
        String hmacSecret,
        boolean schedulerEnabled,
        Duration pollInterval,
        Duration deliveryBackoffBase,
        Duration deliveryBackoffCap,
        Duration defaultExecutionDelay,
        Duration deliveryTimeout,
        Testing testing) {

    /** Test-only switches. Deliberately absent from emulator.yml and from every API (see {@link Dedup}). */
    public record Testing(boolean disableDedup) { }

    public static final int MIN_SECRET_LENGTH = 32;

    public EmulatorProperties {
        requireReal(clientToken, "emulator.client-token (EMULATOR_CLIENT_TOKEN)");
        requireReal(adminToken, "emulator.admin-token (EMULATOR_ADMIN_TOKEN)");
        requireReal(hmacSecret, "emulator.hmac-secret (INBOUND_HMAC_SECRET)");
        if (clientToken.equals(adminToken)) {
            throw new IllegalStateException(
                    "emulator.client-token and emulator.admin-token must differ: the client token must not open the admin API");
        }
        if (hmacSecret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException(
                    "emulator.hmac-secret (INBOUND_HMAC_SECRET) must be at least " + MIN_SECRET_LENGTH + " characters");
        }
        if (callbackUrl == null || callbackUrl.isBlank()) {
            throw new IllegalStateException("emulator.callback-url (EMULATOR_CALLBACK_URL) must not be empty");
        }
        pollInterval = pollInterval == null ? Duration.ofMillis(300) : pollInterval;
        deliveryBackoffBase = deliveryBackoffBase == null ? Duration.ofSeconds(1) : deliveryBackoffBase;
        deliveryBackoffCap = deliveryBackoffCap == null ? Duration.ofSeconds(30) : deliveryBackoffCap;
        defaultExecutionDelay = defaultExecutionDelay == null ? Duration.ofSeconds(1) : defaultExecutionDelay;
        deliveryTimeout = deliveryTimeout == null ? Duration.ofSeconds(5) : deliveryTimeout;
        testing = testing == null ? new Testing(false) : testing;
    }

    /** A claimed-in-flight delivery is retried after this lease (twice the call timeout covers a duplicate delivery). */
    public Duration deliveryLease() {
        return deliveryTimeout.multipliedBy(2);
    }

    private static void requireReal(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must not be empty");
        }
        String v = value.toLowerCase(Locale.ROOT);
        if (v.contains("change-me") || v.contains("changeme")) {
            throw new IllegalStateException(name + " is a placeholder value (change-me); set a real secret");
        }
    }
}
