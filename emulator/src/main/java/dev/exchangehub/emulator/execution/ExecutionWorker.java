package dev.exchangehub.emulator.execution;

import dev.exchangehub.emulator.common.Sql;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes due operations from the persistent execution queue, at most once per operationKey (spec 6.2).
 * Claims rows with {@code FOR UPDATE SKIP LOCKED}. Called by the scheduler in production and directly by tests.
 */
@Component
public class ExecutionWorker {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ExecutionService executions;

    public ExecutionWorker(JdbcClient jdbc, PlatformTransactionManager tm, Clock clock, ExecutionService executions) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.clock = clock;
        this.executions = executions;
    }

    /** @return number of operations executed in this pass */
    public int runOnce() {
        int n = 0;
        while (Boolean.TRUE.equals(tx.execute(s -> executeNext()))) {
            n++;
        }
        return n;
    }

    private boolean executeNext() {
        Optional<UUID> key = jdbc.sql("""
                select operation_key from execution_queue where due_at <= ?
                order by due_at, operation_key limit 1 for update skip locked""")
                .param(Sql.ts(clock.instant())).query(UUID.class).optional();
        if (key.isEmpty()) {
            return false;
        }
        jdbc.sql("delete from execution_queue where operation_key = ?").param(key.get()).update();
        executions.execute(key.get());
        return true;
    }
}
