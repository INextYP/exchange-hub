package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.common.RowLocks;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL of {@code dispatch_outbox}. All times are parameters from the injected Clock, never SQL {@code now()} (spec §7.2). */
@Repository
class OutboxRepository {

    private final JdbcClient jdbc;
    private final RowLocks locks;

    OutboxRepository(JdbcClient jdbc, RowLocks locks) {
        this.jdbc = jdbc;
        this.locks = locks;
    }

    static OffsetDateTime ts(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    void insert(UUID id, UUID taskId, OutboxRow.Kind kind, Instant due, String trigger, int consecutiveFailures, Instant now) {
        jdbc.sql("""
                        insert into dispatch_outbox (id, task_id, kind, state, trigger, consecutive_failures, next_attempt_at, created_at, updated_at)
                        values (:id, :task, :kind, 'PENDING', :trigger, :failures, :due, :now, :now)""")
                .param("id", id).param("task", taskId).param("kind", kind.name()).param("trigger", trigger)
                .param("failures", consecutiveFailures).param("due", ts(due)).param("now", ts(now)).update();
    }

    /** The active record of a task (at most one, unique index), locked for the rest of the transaction. */
    Optional<OutboxRow> lockActive(UUID taskId) {
        return locks.lockTaskThenActiveOutbox(taskId).flatMap(this::findById);
    }

    Optional<OutboxRow> findById(UUID id) {
        return jdbc.sql("select * from dispatch_outbox where id = :id").param("id", id).query(OutboxRepository::map).optional();
    }

    Optional<OutboxRow> findActive(UUID taskId) {
        return jdbc.sql("select * from dispatch_outbox where task_id = :t and state in ('PENDING', 'IN_FLIGHT')")
                .param("t", taskId).query(OutboxRepository::map).optional();
    }

    /** Cancels whatever is active for the task (a worker that holds it will find its lease gone: LEASE_LOST). */
    int cancelActive(UUID taskId, Instant now) {
        return jdbc.sql("""
                        update dispatch_outbox set state = 'CANCELLED', lease_until = null, lease_owner = null,
                               version = version + 1, updated_at = :now
                        where task_id = :t and state in ('PENDING', 'IN_FLIGHT')""")
                .param("t", taskId).param("now", ts(now)).update();
    }

    /**
     * Spec §7.4 step 2, first half: the task of the oldest ready record (or one with an expired lease) is locked, or skipped
     * when another transaction holds it, so a claim never waits and never locks against the order (see {@link RowLocks}).
     * The snapshot is not locked on the outbox side yet: call {@link #lockDue} next.
     */
    Optional<OutboxRow> claimCandidate(Instant now) {
        return locks.claimCandidate(now).flatMap(c -> findById(c.outboxId()));
    }

    /** Second half: the outbox row, re-read after the lock, if it is still claimable. */
    Optional<OutboxRow> lockDue(OutboxRow candidate, Instant now) {
        return locks.lockTaskThenOutboxIfDue(candidate.taskId(), candidate.id(), now) ? findById(candidate.id()) : Optional.empty();
    }

    /** A claim that fails must not block the queue: push the record out by a pause and remember why. */
    void postpone(UUID id, Instant due, int failures, String error, Instant now) {
        jdbc.sql("""
                        update dispatch_outbox set
                               next_attempt_at = case when state = 'PENDING' then :due else next_attempt_at end,
                               lease_until = case when state = 'IN_FLIGHT' then :due else lease_until end,
                               consecutive_failures = :f, last_error = :err, version = version + 1, updated_at = :now
                        where id = :id and state in ('PENDING', 'IN_FLIGHT')""")
                .param("id", id).param("due", ts(due)).param("f", failures).param("err", error).param("now", ts(now)).update();
    }

    /** @return the new version of the record */
    long markClaimed(UUID id, OutboxRow.Kind kind, String trigger, String owner, Instant leaseUntil, Instant now) {
        return jdbc.sql("""
                        update dispatch_outbox set state = 'IN_FLIGHT', kind = :kind, trigger = :trigger, lease_owner = :owner,
                               lease_until = :lease, attempts = attempts + 1, version = version + 1, updated_at = :now
                        where id = :id returning version""")
                .param("id", id).param("kind", kind.name()).param("trigger", trigger).param("owner", owner)
                .param("lease", ts(leaseUntil)).param("now", ts(now)).query(Long.class).single();
    }

    /** Lease fencing (spec §4.3): true only if the record is still held by this worker at the version it claimed. */
    boolean lockOwned(UUID taskId, UUID id, String owner, long version) {
        return locks.lockTaskThenOutboxIfOwned(taskId, id, owner, version);
    }

    void reschedule(UUID id, OutboxRow.Kind kind, Instant due, int failures, String lastError, Instant now) {
        jdbc.sql("""
                        update dispatch_outbox set state = 'PENDING', kind = :kind, next_attempt_at = :due, consecutive_failures = :f,
                               last_error = :err, trigger = case when trigger in ('MANUAL', 'LEASE_EXPIRED') then 'AUTO' else trigger end,
                               lease_until = null, lease_owner = null, version = version + 1, updated_at = :now
                        where id = :id and state = 'IN_FLIGHT'""")
                .param("id", id).param("kind", kind.name()).param("due", ts(due)).param("f", failures)
                .param("err", lastError).param("now", ts(now)).update();
    }

    /** Closes the record handled by this worker (the listener may already have cancelled it: then nothing is updated). */
    void finish(UUID id, Instant now) {
        jdbc.sql("""
                        update dispatch_outbox set state = 'DONE', lease_until = null, lease_owner = null, last_error = null,
                               version = version + 1, updated_at = :now
                        where id = :id and state = 'IN_FLIGHT'""")
                .param("id", id).param("now", ts(now)).update();
    }

    void cancel(UUID id, Instant now) {
        jdbc.sql("""
                        update dispatch_outbox set state = 'CANCELLED', lease_until = null, lease_owner = null,
                               version = version + 1, updated_at = :now where id = :id and state in ('PENDING', 'IN_FLIGHT')""")
                .param("id", id).param("now", ts(now)).update();
    }

    void makeDue(UUID id, Instant due, String trigger, Instant now) {
        jdbc.sql("""
                        update dispatch_outbox set next_attempt_at = :due, trigger = :trigger, version = version + 1, updated_at = :now
                        where id = :id and state = 'PENDING'""")
                .param("id", id).param("due", ts(due)).param("trigger", trigger).param("now", ts(now)).update();
    }

    private static OutboxRow map(ResultSet rs, int i) throws SQLException {
        return new OutboxRow(rs.getObject("id", UUID.class), rs.getObject("task_id", UUID.class),
                OutboxRow.Kind.valueOf(rs.getString("kind")), OutboxRow.State.valueOf(rs.getString("state")),
                rs.getString("trigger"), rs.getInt("attempts"), rs.getInt("consecutive_failures"),
                instant(rs, "next_attempt_at"), instant(rs, "lease_until"), rs.getString("lease_owner"), rs.getLong("version"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime o = rs.getObject(column, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }
}
