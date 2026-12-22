package dev.exchangehub.app.tasks.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("exchange-hub.idempotency")
record IdempotencyProperties(@DefaultValue("30m") Duration similarWindow) { }
