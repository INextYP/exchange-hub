package dev.exchangehub.emulator.common;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Emulator configuration ({@code emulator.*}). Fail-fast (spec 12): empty tokens or an HMAC secret shorter than
 * 32 characters make the application refuse to start.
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
        Duration deliveryTimeout) {

    public static final int MIN_SECRET_LENGTH = 32;

    public EmulatorProperties {
        if (clientToken == null || clientToken.isBlank()) {
            throw new IllegalStateException("emulator.client-token (EMULATOR_CLIENT_TOKEN) must not be empty");
        }
        if (adminToken == null || adminToken.isBlank()) {
            throw new IllegalStateException("emulator.admin-token (EMULATOR_ADMIN_TOKEN) must not be empty");
        }
        if (hmacSecret == null || hmacSecret.length() < MIN_SECRET_LENGTH) {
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
    }
}
