package dev.exchangehub.emulator.common;

import dev.exchangehub.emulator.delivery.DeliveryWorker;
import dev.exchangehub.emulator.execution.ExecutionWorker;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Background polling of both workers; only when {@code emulator.scheduler-enabled=true} (tests drive workers directly). */
@Component
@ConditionalOnProperty(prefix = "emulator", name = "scheduler-enabled", havingValue = "true")
public class Scheduling {

    private static final Logger log = LoggerFactory.getLogger(Scheduling.class);

    private final EmulatorProperties props;
    private final ExecutionWorker execution;
    private final DeliveryWorker delivery;
    private ScheduledExecutorService executor;

    public Scheduling(EmulatorProperties props, ExecutionWorker execution, DeliveryWorker delivery) {
        this.props = props;
        this.execution = execution;
        this.delivery = delivery;
    }

    @PostConstruct
    void start() {
        executor = Executors.newScheduledThreadPool(2);
        long ms = props.pollInterval().toMillis();
        executor.scheduleWithFixedDelay(() -> guarded(execution::runOnce), ms, ms, TimeUnit.MILLISECONDS);
        executor.scheduleWithFixedDelay(() -> guarded(delivery::runOnce), ms, ms, TimeUnit.MILLISECONDS);
    }

    private static void guarded(java.util.function.IntSupplier task) {
        try {
            task.getAsInt();
        } catch (RuntimeException e) {
            log.error("worker pass failed", e);
        }
    }

    @PreDestroy
    void stop() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}
