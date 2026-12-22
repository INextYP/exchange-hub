package dev.exchangehub.app.inbound;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Defaults are the values of the spec (7.5): window 300 s, a signed body above 64 KB is quarantined truncated, a body above
 * 1 MB is refused unstored, a record stuck in RECEIVED is reprocessed after 60 s.
 */
@ConfigurationProperties("exchange-hub.inbound")
record InboundProperties(
        @DefaultValue("") String hmacSecret,
        @DefaultValue("300s") Duration signatureWindow,
        @DefaultValue("65536") int maxBodyBytes,
        @DefaultValue("1048576") int maxAcceptedBytes,
        @DefaultValue("60s") Duration reprocessAfter,
        @DefaultValue("true") boolean schedulerEnabled,
        @DefaultValue("30s") Duration reprocessPoll,
        @DefaultValue("5") int maxProcessAttempts) { }
