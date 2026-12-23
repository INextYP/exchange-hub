package dev.exchangehub.app.demo;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The emulator admin API as seen by the demo module. The admin token stays on the server ({@code EMULATOR_ADMIN_TOKEN}). */
@ConfigurationProperties("exchange-hub.emulator")
record DemoEmulatorProperties(
        @DefaultValue("http://localhost:8081") String baseUrl,
        @DefaultValue("") String adminToken,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout) { }
