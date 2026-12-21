package dev.exchangehub.emulator.execution;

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

    private record Outcome(String outcome, String code) { }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final FaultService faults;
    private final OutboundMessages messages;
    private final JsonMapper mapper;

    public ExecutionService(JdbcClient jdbc, PlatformTransactionManager tm, Clock clock, FaultService faults,
            OutboundMessages messages, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.clock = clock;
        this.faults = faults;
        this.messages = messages;
        this.mapper = mapper;
    }

    /** Executes the operation now (synchronously), regardless of its queue time. Used by the lost-response fault. */
    public void executeNow(UUID key) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("delete from execution_queue where operation_key = ?").param(key).update();
            execute(key);
        });
    }

    /** Must run inside a transaction. */
    void execute(UUID key) {
        Optional<String[]> op = jdbc.sql("select operation_type, payload from operations where operation_key = ? for update")
                .param(key).query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)}).optional();
        if (op.isEmpty()) {
            return; // forgotten between claim and execution
        }
        Instant now = clock.instant();
        Optional<Outcome> existing = jdbc.sql("select outcome, result_code from executions where operation_key = ?")
                .param(key).query((rs, i) -> new Outcome(rs.getString(1), rs.getString(2))).optional();
        Outcome outcome;
        if (existing.isPresent()) {
            outcome = existing.get(); // already executed (e.g. forgotten and re-submitted): never a second time
        } else {
            outcome = decide(op.get()[0], op.get()[1]);
            jdbc.sql("""
                    insert into executions (operation_key, executed_at, outcome, result_code) values (?, ?, ?, ?)
                    on conflict (operation_key) do nothing""")
                    .param(key).param(Sql.ts(now)).param(outcome.outcome()).param(outcome.code()).update();
        }
        jdbc.sql("""
                update operations set status = ?, executed_at = ?, result_outcome = ?, result_code = ?, next_sequence = 3
                where operation_key = ?""")
                .param("SUCCEEDED".equals(outcome.outcome()) ? "COMPLETED" : "FAILED").param(Sql.ts(now))
                .param(outcome.outcome()).param(outcome.code()).param(key).update();
        createResultMessage(key, outcome, now);
    }

    private void createResultMessage(UUID key, Outcome outcome, Instant now) {
        boolean exists = jdbc.sql("select count(*) from outbound_messages where operation_key = ? and sequence = 2")
                .param(key).query(Long.class).single() > 0;
        if (exists) {
            return;
        }
        boolean drop = faults.consume(Counter.DROP_RESULT);
        boolean reorder = faults.consume(Counter.REORDER);
        long delay = faults.get().number("resultDelayMs");
        Instant due = now.plusMillis(delay);
        if (reorder) {
            // deliver RESULT before a still undelivered PROGRESS: due_at strictly before PROGRESS's
            Optional<Instant> progressDue = jdbc.sql("""
                    select due_at from outbound_messages where operation_key = ? and sequence = 1 and state = 'PENDING'""")
                    .param(key).query((rs, i) -> Sql.instant(rs, "due_at")).optional();
            if (progressDue.isPresent()) {
                due = progressDue.get().minusMillis(1);
            }
        }
        messages.create(key, 2, "RESULT", outcome.outcome(), outcome.code(),
                "SUCCEEDED".equals(outcome.outcome()) ? "executed" : "execution failed", now, due, drop ? "DROPPED" : "PENDING");
    }

    private Outcome decide(String type, String payloadJson) {
        String amount = mapper.readTree(payloadJson).path("amount").asString(null);
        if (amount != null && new BigDecimal(amount).compareTo(AMOUNT_LIMIT) > 0) {
            return new Outcome("FAILED", "AMOUNT_LIMIT_EXCEEDED");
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
        return new Outcome("SUCCEEDED", prefix + String.format("%06d", n));
    }
}
