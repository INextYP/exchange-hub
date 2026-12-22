package dev.exchangehub.emulator.common;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Per-key metrics (H07). Atomic increments; they join the caller's transaction. */
@Component
public class OperationMetrics {

    private final JdbcClient jdbc;

    public OperationMetrics(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A repeat arrived and was cut off (duplicate submit, or an execution attempt stopped by the guard). */
    public void duplicateSuppressed(UUID key) {
        jdbc.sql("update operations set duplicates_suppressed = duplicates_suppressed + 1 where operation_key = ?")
                .param(key).update();
    }

    public void statusRequest(UUID key) {
        jdbc.sql("update operations set status_requests = status_requests + 1 where operation_key = ?")
                .param(key).update();
    }
}
