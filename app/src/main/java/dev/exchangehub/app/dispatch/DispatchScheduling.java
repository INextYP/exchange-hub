package dev.exchangehub.app.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Production trigger of the dispatcher. Tests switch it off ({@code exchange-hub.dispatch.scheduler-enabled=false}) and call
 * {@link Dispatcher#runOnce()} themselves, so no scheduling race can hide a logic error (ADR-0007).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "exchange-hub.dispatch", name = "scheduler-enabled", havingValue = "true", matchIfMissing = true)
class DispatchScheduling {

    private static final Logger log = LoggerFactory.getLogger(DispatchScheduling.class);

    private final ObjectProvider<Dispatcher> dispatcher;

    DispatchScheduling(ObjectProvider<Dispatcher> dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${exchange-hub.dispatch.poll-interval:500ms}")
    void tick() {
        try {
            dispatcher.getObject().runOnce();
        } catch (RuntimeException e) {
            log.error("dispatcher pass failed; claimed records are recovered by lease expiry", e);
        }
    }
}
