package dev.exchangehub.app.reconciliation;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The thread that runs reconciliation jobs (H30): one, dedicated, so that a long run never takes a request thread or the
 * dispatcher's scheduler. Only one run exists at a time anyway (the database guard in {@link Reconciliations}); the single thread
 * is the second line. The harness registers its own executor under the same name, which it runs on demand.
 */
@Configuration(proxyBeanMethods = false)
class ReconciliationConfig {

    @Bean(name = "reconciliationExecutor", destroyMethod = "shutdownNow")
    @ConditionalOnMissingBean(name = "reconciliationExecutor")
    ExecutorService reconciliationExecutor() {
        return Executors.newSingleThreadExecutor(job -> {
            Thread t = new Thread(job, "reconciliation");
            t.setDaemon(true);
            return t;
        });
    }
}
