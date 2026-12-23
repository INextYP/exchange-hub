package dev.exchangehub.app.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code exchange-hub.demo.enabled} ({@code DEMO_ENABLED}): without it every {@code /api/demo} route answers 404.
 * {@code seed-tasks}: how many tasks the demo profile seeds into an empty database at startup (0 = none, PR8).
 */
@ConfigurationProperties("exchange-hub.demo")
record DemoProperties(@DefaultValue("false") boolean enabled, @DefaultValue("0") int seedTasks) { }
