package dev.exchangehub.app.inbound;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Production trigger of the reprocessor; tests switch it off and call {@link InboundReprocessor#runOnce()} themselves. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "exchange-hub.inbound", name = "scheduler-enabled", havingValue = "true", matchIfMissing = true)
class InboundScheduling {

    private static final Logger log = LoggerFactory.getLogger(InboundScheduling.class);

    private final ObjectProvider<InboundReprocessor> reprocessor;

    InboundScheduling(ObjectProvider<InboundReprocessor> reprocessor) {
        this.reprocessor = reprocessor;
    }

    @Scheduled(fixedDelayString = "${exchange-hub.inbound.reprocess-poll:30s}")
    void tick() {
        try {
            reprocessor.getObject().runOnce();
        } catch (RuntimeException e) {
            log.error("inbound reprocessing pass failed", e);
        }
    }
}
