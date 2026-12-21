package dev.exchangehub.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.emulator.execution.ExecutionWorker;
import dev.exchangehub.emulator.support.EmulatorTest;
import dev.exchangehub.emulator.support.TestDb;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class ExecutionTest extends EmulatorTest {

    @Test
    void executesAtDueTimeOfTheEmulatorClock() {
        emu.setFaults("executionDelayMs", 5000);
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        emu.pump();
        assertThat(emu.executionCount(key)).isZero();
        emu.advanceAndPump(Duration.ofSeconds(4));
        assertThat(emu.executionCount(key)).isZero();
        emu.advanceAndPump(Duration.ofSeconds(1));
        assertThat(emu.executionCount(key)).isEqualTo(1);
    }

    @Test
    void amountAboveLimitFailsOtherwiseSucceeds() {
        UUID ok = UUID.randomUUID();
        UUID big = UUID.randomUUID();
        UUID edge = UUID.randomUUID();
        emu.submit(ok, "CONTRACT-001", "100.00");
        emu.submit(big, "CONTRACT-002", "1000000.01");
        emu.submit(edge, "CONTRACT-003", "1000000");
        emu.pump();
        assertThat(emu.status(ok).at("/status").asString()).isEqualTo("COMPLETED");
        assertThat(emu.status(edge).at("/status").asString()).isEqualTo("COMPLETED");
        var f = emu.status(big);
        assertThat(f.at("/status").asString()).isEqualTo("FAILED");
        assertThat(f.at("/latestResult/outcome").asString()).isEqualTo("FAILED");
        assertThat(f.at("/latestResult/resultCode").asString()).isEqualTo("AMOUNT_LIMIT_EXCEEDED");
    }

    @Test
    void anExistingExecutionFactPreventsASecondExecution() {
        UUID key = UUID.randomUUID();
        emu.submit(key, "CONTRACT-001", "100.00");
        // the execution fact already exists (e.g. recorded by a concurrent worker): the primary key forbids another
        insertExecution(key);
        emu.pump();
        assertThat(emu.executionCount(key)).isEqualTo(1);
        assertThat(emu.count("select count(*) from executions where operation_key = ?", key)).isEqualTo(1);
        assertThat(emu.count("select count(*) from execution_queue")).as("queue drained").isZero();
    }

    @Test
    void concurrentWorkersExecuteEachOperationOnce() throws Exception {
        int n = 20;
        for (int i = 0; i < n; i++) {
            emu.submit(UUID.randomUUID(), "CONTRACT-" + (100 + i), "10.00");
        }
        var worker = emu.context().getBean(ExecutionWorker.class);
        var pool = Executors.newFixedThreadPool(4);
        var futures = new ArrayList<Future<Integer>>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                int total = 0;
                int c;
                while ((c = worker.runOnce()) > 0) {
                    total += c;
                }
                return total;
            }));
        }
        int executed = 0;
        for (var f : futures) {
            executed += f.get();
        }
        pool.shutdown();
        assertThat(executed).isEqualTo(n);
        assertThat(emu.count("select count(*) from executions")).isEqualTo(n);
        assertThat(emu.admin("GET", "/api/v1/admin/stats", null).at("/operationsExecutedMoreThanOnce").asInt()).isZero();
    }

    private void insertExecution(UUID key) {
        TestDb.Db db = TestDb.get();
        try (var c = DriverManager.getConnection(db.url(), db.user(), db.password());
             var st = c.prepareStatement("insert into executions (operation_key, executed_at, outcome, result_code) "
                     + "values (?, now(), 'SUCCEEDED', 'CERT-EXTERNAL')")) {
            st.setObject(1, key);
            st.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
