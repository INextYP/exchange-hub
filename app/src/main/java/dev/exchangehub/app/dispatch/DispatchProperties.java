package dev.exchangehub.app.dispatch;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Defaults are the values of the spec: lease 60 s (§7.4), pause 2 s..5 min (§7.2), attention 15 min (§4.1), result timeout 10 min (§7.3); a Retry-After above {@code maxRetryAfter} is cut to it. */
@ConfigurationProperties("exchange-hub.dispatch")
record DispatchProperties(
        @DefaultValue("true") boolean schedulerEnabled,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("20") int batchSize,
        @DefaultValue("60s") Duration lease,
        @DefaultValue("2s") Duration backoffBase,
        @DefaultValue("5m") Duration backoffCap,
        @DefaultValue("15m") Duration attentionAfter,
        @DefaultValue("10m") Duration resultTimeout,
        @DefaultValue("10m") Duration maxRetryAfter) { }
