package dev.exchangehub.app.common;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The only place in the application that takes row locks (review PR4, leader's rule). The lock order is one and the same
 * for every path: <b>the task row first, then its outbox row</b>. A path that takes only the task lock uses
 * {@link #lockTask}; a path that needs the outbox row goes through a {@code lockTaskThenOutbox...} method, which takes the
 * task lock itself (a no-op if the transaction already holds it) before it touches the outbox row. So no caller can lock in
 * the wrong order, and {@code LockingStructureTest} fails the build if a row lock appears anywhere else. Must be called
 * inside a transaction.
 */
@Component
public class RowLocks {

    /** A task with a record that is ready to be claimed; neither row is waited for, the task row is locked. */
    public record Candidate(UUID outboxId, UUID taskId) { }

    private final JdbcClient jdbc;

    RowLocks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime ts(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    /** Locks the task row; waits if another transaction holds it. @return false if there is no such task */
    public boolean lockTask(UUID taskId) {
        return jdbc.sql("select 1 from tasks where id = :id for update").param("id", taskId).query(Integer.class).optional().isPresent();
    }

    /** Task, then the active (pending or in-flight) outbox row of the task. @return the id of that row, if there is one */
    public Optional<UUID> lockTaskThenActiveOutbox(UUID taskId) {
        lockTask(taskId);
        return jdbc.sql("select id from dispatch_outbox where task_id = :t and state in ('PENDING', 'IN_FLIGHT') for update")
                .param("t", taskId).query(UUID.class).optional();
    }

    /**
     * Claim step 1 (spec §7.4): the oldest ready record, or one whose lease expired, whose <b>task</b> is not locked by
     * another transaction. That task row is locked here; rows held by other workers are skipped, never waited for.
     */
    public Optional<Candidate> claimCandidate(Instant now) {
        return jdbc.sql("""
                        select o.id as outbox_id, o.task_id from dispatch_outbox o join tasks t on t.id = o.task_id
                        where (o.state = 'PENDING' and o.next_attempt_at <= :now) or (o.state = 'IN_FLIGHT' and o.lease_until < :now)
                        order by o.next_attempt_at, o.id limit 1
                        for update of t skip locked""")
                .param("now", ts(now))
                .query((rs, i) -> new Candidate(rs.getObject("outbox_id", UUID.class), rs.getObject("task_id", UUID.class))).optional();
    }

    /** Claim step 2: task (already ours), then the outbox row, if it is still ready or its lease is still expired. */
    public boolean lockTaskThenOutboxIfDue(UUID taskId, UUID outboxId, Instant now) {
        lockTask(taskId);
        return jdbc.sql("""
                        select 1 from dispatch_outbox where id = :id
                        and ((state = 'PENDING' and next_attempt_at <= :now) or (state = 'IN_FLIGHT' and lease_until < :now))
                        for update""")
                .param("id", outboxId).param("now", ts(now)).query(Integer.class).optional().isPresent();
    }

    /** Lease fencing (spec §4.3): task, then the outbox row, only if this worker still holds it at the version it claimed. */
    public boolean lockTaskThenOutboxIfOwned(UUID taskId, UUID outboxId, String owner, long version) {
        lockTask(taskId);
        return jdbc.sql("select 1 from dispatch_outbox where id = :id and state = 'IN_FLIGHT' and lease_owner = :o and version = :v for update")
                .param("id", outboxId).param("o", owner).param("v", version).query(Integer.class).optional().isPresent();
    }
}
