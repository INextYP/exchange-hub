package dev.exchangehub.emulator.faults;

import dev.exchangehub.emulator.common.EmulatorProperties;
import dev.exchangehub.emulator.common.Sql;
import java.time.Clock;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Persistent fault configuration (table {@code fault_config}). {@code *Next} counters are decremented in the
 * database, so they survive a restart and switch themselves off at zero. All methods join a surrounding transaction.
 */
@Service
public class FaultService {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper mapper;
    private final Clock clock;
    private final long defaultExecutionDelayMs;

    public FaultService(JdbcClient jdbc, PlatformTransactionManager tm, JsonMapper mapper, Clock clock,
            EmulatorProperties props) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.mapper = mapper;
        this.clock = clock;
        this.defaultExecutionDelayMs = props.defaultExecutionDelay().toMillis();
    }

    public FaultConfig get() {
        return read(false);
    }

    public FaultConfig put(FaultConfig config) {
        tx.executeWithoutResult(s -> write(config));
        return config;
    }

    public FaultConfig reset() {
        return put(FaultConfig.defaults(defaultExecutionDelayMs));
    }

    public FaultConfig parse(tools.jackson.databind.JsonNode json) {
        return FaultConfig.fromJson(json, defaultExecutionDelayMs);
    }


    /**
     * @return true if the counter was positive; it is decremented (and so switches off at zero). The common case
     *         (counter at zero) is a plain read without a lock; the row is locked only to decrement, and only until
     *         the surrounding transaction commits, so callers must not hold it across slow calls.
     */
    public boolean consume(Counter counter) {
        if (read(false).count(counter) <= 0) {
            return false;
        }
        Boolean consumed = tx.execute(s -> {
            FaultConfig c = read(true);
            long n = c.count(counter);
            if (n <= 0) {
                return false;
            }
            write(c.withCount(counter, n - 1));
            return true;
        });
        return Boolean.TRUE.equals(consumed);
    }

    private FaultConfig read(boolean lock) {
        Optional<String> json = jdbc.sql("select config from fault_config where id = 1" + (lock ? " for update" : ""))
                .query(String.class).optional();
        return json.map(j -> FaultConfig.fromJson(mapper.readTree(j), defaultExecutionDelayMs))
                .orElseGet(() -> FaultConfig.defaults(defaultExecutionDelayMs));
    }

    private void write(FaultConfig c) {
        jdbc.sql("""
                insert into fault_config (id, config, updated_at) values (1, ?, ?)
                on conflict (id) do update set config = excluded.config, updated_at = excluded.updated_at""")
                .param(mapper.writeValueAsString(c.toJson(mapper)))
                .param(Sql.ts(clock.instant()))
                .update();
    }
}
