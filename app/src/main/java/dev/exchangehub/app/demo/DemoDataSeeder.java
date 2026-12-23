package dev.exchangehub.app.demo;

import dev.exchangehub.app.common.StartupFailure;
import dev.exchangehub.app.common.WorkGate;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Demo fixture loader (spec §11, PR8): in the {@code demo} profile, when the tasks table is empty, seeds
 * {@code exchange-hub.demo.seed-tasks} tasks into both databases: the executed operations into the emulator (admin API, keys
 * are deterministic so a repeat is harmless), then the app's own tables in one transaction, then the operations the emulator still
 * has to execute (their callbacks need the tasks to exist). The dispatcher gate ({@link WorkGate}) is closed while this runs, so
 * the dispatcher touches no seeded task before the emulator has all its operations (H29).
 *
 * <p>This is a fixture loader, not a business flow: it writes rows with plain batched SQL in the app's tables (tasks,
 * outbox, attempts, inbound and processed messages, audit) and deliberately bypasses the state machine, which would be
 * orders of magnitude slower and would stamp the seed with the present time. It lives in the demo module, is never
 * loaded outside the demo profile, and does nothing when any task exists. The content is made by {@link SeedPlanner}.
 */
@Component
@Profile("demo")
@Order(Ordered.LOWEST_PRECEDENCE) // after the demo users (identity's seeder is Order(0))
class DemoDataSeeder implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(DemoDataSeeder.class);
    private static final int BATCH = 2000;
    private static final Set<String> JSON_COLUMNS = Set.of("headers", "details");
    private static final List<String> TABLE_ORDER = List.of("tasks", "dispatch_outbox", "dispatch_attempt", "inbound_message", "processed_message");

    private final DemoProperties props;
    private final JdbcTemplate jdbc;
    private final EmulatorAdmin emulator;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String hmacSecret;
    private final DemoSeedHealthIndicator health;
    private final WorkGate gate;
    private final StartupFailure startupFailure;

    DemoDataSeeder(DemoProperties props, JdbcTemplate jdbc, EmulatorAdmin emulator, Clock clock, PlatformTransactionManager tm,
                   DemoSeedHealthIndicator health, WorkGate gate, StartupFailure startupFailure,
                   @Value("${exchange-hub.inbound.hmac-secret:}") String hmacSecret) {
        this.health = health;
        this.gate = gate;
        this.startupFailure = startupFailure;
        if (props.seedTasks() > 0) {
            gate.close(); // from bean creation, i.e. before the scheduler starts; opened in run() whatever happens
        }
        this.props = props;
        this.jdbc = jdbc;
        this.emulator = emulator;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
        this.hmacSecret = hmacSecret;
    }

    /** Runs the seed and reports to {@code /actuator/health} (component {@code demoSeed}): DOWN until this returns. */
    @Override
    public void run(ApplicationArguments args) {
        try {
            if (seed()) {
                health.done(); // a failed seed has already reported its reason in failed(...)
            }
        } catch (Throwable e) { // an Error (OutOfMemoryError, a linkage error) too: the health must not stay DOWN for ever
            LOG.error("Demo seed failed unexpectedly", e);
            failed("unexpected error: " + e, false);
        } finally {
            gate.release(); // done, skipped or failed: the dispatcher may go on
        }
    }

    /** Reports a failed seed where a reviewer looks: the health component and the integration banner (startup failure), not only the log. */
    private boolean failed(String reason, boolean partial) {
        String recovery = partial ? "Reset both databases and start again, or send the missing in-flight operations to the emulator POST /api/v1/admin/seed."
                : "Fix the cause and restart the application (an untouched database is seeded again), or drop the databases and start again.";
        startupFailure.report(reason + " " + recovery);
        health.failed(reason, recovery);
        return false;
    }

    /** @return false when the seed failed or is incomplete; a skip is not a failure */
    private boolean seed() {
        int n = props.seedTasks();
        if (n <= 0) {
            return true;
        }
        Long existing = jdbc.queryForObject("select count(*) from tasks", Long.class);
        if (existing != null && existing > 0) {
            LOG.info("Demo seed skipped: the database already has {} tasks", existing);
            return true;
        }
        List<SeedPlanner.User> initiators = jdbc.query("select id, username from users where role = 'INITIATOR' order by username",
                (rs, i) -> new SeedPlanner.User(rs.getObject("id", UUID.class), rs.getString("username")));
        if (initiators.isEmpty()) {
            LOG.warn("Demo seed skipped: no initiators in the database (exchange-hub.identity.seed-demo-users is off)");
            return true;
        }
        long started = System.nanoTime();
        SeedPlanner.Plan plan = SeedPlanner.plan(n, clock.instant(), initiators, hmacSecret, new java.util.Random(props.seedRandom()));
        List<Map<String, Object>> ops = plan.emulatorOperations;
        // Executed operations first, the app's rows next, and only then the operations the emulator still has to execute:
        // it would complete those within a second and call the app back, and a callback for a task that is not written yet
        // would end in the quarantine.
        List<Map<String, Object>> executed = ops.stream().filter(o -> !"RECEIVED".equals(o.get("status"))).toList();
        List<Map<String, Object>> inFlight = ops.stream().filter(o -> "RECEIVED".equals(o.get("status"))).toList();
        long rows;
        long emulatorMs;
        try {
            seedEmulator(executed);
            emulatorMs = (System.nanoTime() - started) / 1_000_000;
            rows = tx.execute(s -> write(plan));
        } catch (RuntimeException e) {
            // the app database is untouched (one transaction); the emulator may already have the executed operations, which is
            // harmless: the keys are fixed and the next start writes the same content
            LOG.error("Demo seed failed, nothing was written to the app database, the next start tries again: {}", e.toString());
            return failed("nothing was written to the app database: " + e, false);
        }
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) { // idempotent in the emulator (existing keys are ignored)
            try {
                seedEmulator(inFlight);
                last = null;
                break;
            } catch (RuntimeException e) {
                last = e;
            }
        }
        if (last != null) {
            LOG.error("Demo seed INCOMPLETE: the app database has {} tasks, but the emulator did not receive {} in-flight operations ({}). "
                    + "Those tasks will show up as missing externally in a reconciliation. Recovery: drop both databases and start again, "
                    + "or fix the emulator and send them once more through its POST /api/v1/admin/seed (existing keys are ignored).",
                    plan.tasks, inFlight.size(), last.toString());
            return failed("the app database has " + plan.tasks + " tasks, but the emulator did not receive " + inFlight.size() + " in-flight operations: " + last, true);
        }
        LOG.info("Demo seed: {} tasks, {} rows in the app database, {} operations in the emulator, {} ms (emulator part {} ms before the app rows)", plan.tasks, rows,
                ops.size(), (System.nanoTime() - started) / 1_000_000, emulatorMs);
        return true;
    }

    private void seedEmulator(List<Map<String, Object>> ops) {
        for (int from = 0; from < ops.size(); from += 10_000) {
            emulator.seed(ops.subList(from, Math.min(ops.size(), from + 10_000)));
        }
    }

    private long write(SeedPlanner.Plan plan) {
        long rows = 0;
        for (String table : TABLE_ORDER) {
            List<Map<String, Object>> list = plan.rows.get(table);
            if (list != null) {
                rows += insert(table, list);
            }
        }
        rows += insert("audit_log", plan.auditRows);
        return rows;
    }

    private long insert(String table, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        List<String> cols = new ArrayList<>(rows.get(0).keySet());
        StringBuilder sql = new StringBuilder("insert into ").append(table).append(" (").append(String.join(", ", cols)).append(") values (");
        for (int i = 0; i < cols.size(); i++) {
            sql.append(i == 0 ? "" : ", ").append(JSON_COLUMNS.contains(cols.get(i)) ? "cast(? as jsonb)" : "?");
        }
        sql.append(')');
        List<Object[]> batch = new ArrayList<>(BATCH);
        for (Map<String, Object> row : rows) {
            Object[] args = new Object[cols.size()];
            for (int i = 0; i < args.length; i++) {
                Object v = row.get(cols.get(i));
                args[i] = v instanceof Instant t ? OffsetDateTime.ofInstant(t, ZoneOffset.UTC) : v;
            }
            batch.add(args);
            if (batch.size() == BATCH) {
                jdbc.batchUpdate(sql.toString(), batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(sql.toString(), batch);
        }
        return rows.size();
    }
}
