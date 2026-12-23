package dev.exchangehub.app.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code exchange-hub.demo.enabled} ({@code DEMO_ENABLED}): without it every {@code /api/demo} route answers 404. */
@ConfigurationProperties("exchange-hub.demo")
record DemoProperties(@DefaultValue("false") boolean enabled) { }
