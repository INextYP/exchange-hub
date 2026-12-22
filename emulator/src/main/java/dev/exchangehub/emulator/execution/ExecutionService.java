package dev.exchangehub.emulator.execution;

import dev.exchangehub.emulator.common.Dedup;
import dev.exchangehub.emulator.common.OperationMetrics;
import dev.exchangehub.emulator.common.Sql;
import dev.exchangehub.emulator.delivery.OutboundMessages;
import dev.exchangehub.emulator.faults.Counter;
import dev.exchangehub.emulator.faults.FaultService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The execution of one operation. The {@code executions} primary key is the exactly-once guarantee (D03):
 * inserting the row is the execution, a conflict means it has already happened and nothing is executed again.
 */
@Service
public class ExecutionService {

    public static final BigDecimal AMOUNT_LIMIT = new BigDecimal("1000000");

    private record Fact(String outcome, String code, Instant executedAt) { }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final FaultService faults;
    private final OutboundMessages messages;
    private final JsonMapper mapper;
    private final Dedup dedup;
    private final OperationMetrics metrics;

    public ExecutionService(JdbcClient jdbc, PlatformTransactionManager tm, Clock clock, FaultService faults,
            OutboundMessages messages, JsonMapper mapper, Dedup dedup, OperationMetrics metrics) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.clock = clock;
        this.faults = faults;
        this.messages = messages;
        this.mapper = mapper;
        this.dedup = dedup;
        this.metrics = metrics;
    }

    /** Executes the operation now (synchronously), regardless of its queue time. Used by the lost-response fault. */
    public void executeNow(UUID key) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("delete from execution_queue where operation_key = ?").param(key).update();
            execute(key);
        });
    }

    /**
     * Must run inside a transaction. With the guard on, does nothing for an operation that is gone or already
     * executed (a stopped repeat is counted); an execution fact recorded earlier is reused, never executed again.
     * Every real execution adds a row to the independent sensor (execution_log) in this same transaction.
     */
    void execute(UUID key) {
        Optional<String[]> op = jdbc.sql("""
                select operation_type, payload, status, next_sequence from operations where operation_key = ? for update""")
                .param(key).query((rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4)}).optional();
        if (op.isEmpty()) {
            return; // forgotten between claim and execution
        }
        boolean guard = dedup.enabled();
        if (guard && !"RECEIVED".equals(op.get()[2])) {
            metrics.duplicateSuppressed(key); // an execution attempt stopped by the guard
            return;
        }
        Instant now = clock.instant();
        Optional<Fact> existing = guard
                ? jdbc.sql("select outcome, result_code, executed_at from executions where operation_key = ?")
                        .param(key).query((rs, i) -> new Fact(rs.getString(1), rs.getString(2), Sql.instant(rs, "executed_at")))
                        .optional()
                : Optional.empty();
        Fact fact;
        if (existing.isPresent()) {
            fact = existing.get(); // executed before (the operation was forgotten and re-submitted): never a second time
            metrics.duplicateSuppressed(key);
        } else {
            fact = decide(op.get()[0], op.get()[1], now);
            jdbc.sql("""
                    insert into executions (operation_key, executed_at, outcome, result_code) values (?, ?, ?, ?)
                    on conflict (operation_key) do nothing""")
                    .param(key).param(Sql.ts(fact.executedAt())).param(fact.outcome()).param(fact.code()).update();
            logExecution(key, fact.executedAt());
        }
        int sequence = Integer.parseInt(op.get()[3]);
        jdbc.sql("""
                update operations set status = ?, executed_at = coalesce(executed_at, ?), result_outcome = ?,
                  result_code = ?, next_sequence = ? where operation_key = ?""")
                .param("SUCCEEDED".equals(fact.outcome()) ? "COMPLETED" : "FAILED").param(Sql.ts(fact.executedAt()))
                .param(fact.outcome()).param(fact.code()).param(sequence + 1).param(key).update();
        createResultMessage(key, fact, now, sequence);
    }

    /** One row per actual execution side effect: the counter that does not depend on the guard. */
    public void logExecution(UUID key, Instant at) {
        jdbc.sql("""
                insert into execution_log (operation_key, attempt_id, executed_at)
                values (?, (select attempt_id from operation_attempts where operation_key = ? and kind = 'SUBMIT'
                            order by id desc limit 1), ?)""")
                .param(key).param(key).param(Sql.ts(at)).update();
    }

    /**
     * Creates RESULT. With the reorder fault (decided at acceptance) PROGRESS is HELD: it is released with the same
     * due time and RESULT is made due 1 ms earlier, so RESULT is always delivered first.
     */
    private void createResultMessage(UUID key, Fact fact, Instant now, int sequence) {
        boolean drop = faults.consume(Counter.DROP_RESULT);
        Instant due = now.plusMillis(faults.get().number("resultDelayMs"));
        int released = jdbc.sql("""
                update outbound_messages set state = 'PENDING', due_at = ?
                where operation_key = ? and sequence = 1 and state = 'HELD'""")
                .param(Sql.ts(due)).param(key).update();
        Instant resultDue = released > 0 ? due.minusMillis(1) : due;
        messages.create(key, sequence, "RESULT", fact.outcome(), fact.code(),
                "SUCCEEDED".equals(fact.outcome()) ? "executed" : "execution failed", now, resultDue,
                drop ? "DROPPED" : "PENDING");
    }

    private Fact decide(String type, String payloadJson, Instant now) {
        String amount = mapper.readTree(payloadJson).path("amount").asString(null);
        if (amount != null && new BigDecimal(amount).compareTo(AMOUNT_LIMIT) > 0) {
            return new Fact("FAILED", "AMOUNT_LIMIT_EXCEEDED", now);
        }
        long n = jdbc.sql("""
                insert into counters (name, value) values ('result_code', 1)
                on conflict (name) do update set value = counters.value + 1 returning value""")
                .query(Long.class).single();
        String prefix = switch (type) {
            case "UPDATE_ADDRESS" -> "ADDR-";
            case "CLOSE_CONTRACT" -> "CLOSE-";
            default -> "CERT-";
        };
        return new Fact("SUCCEEDED", prefix + String.format("%06d", n), now);
    }
}
