package dev.exchangehub.app.dispatch;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The external system (the emulator) as seen by the app. The client token comes from {@code EMULATOR_CLIENT_TOKEN}. */
@ConfigurationProperties("exchange-hub.emulator")
record EmulatorProperties(
        @DefaultValue("http://localhost:8081") String baseUrl,
        @DefaultValue("") String clientToken,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout) { }
