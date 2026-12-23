package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.common.ApiException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What other modules (operator, reconciliation) may ask {@code dispatch}: the attempt history, the next planned attempt
 * and whether an attempt is running right now. A manual retry (T12) is {@code TaskStateMachine.fire(MANUAL_RETRY)}: the
 * outbox listener makes the record due; the caller only has to check {@link #requireNoAttemptInFlight} first.
 */
@Service
public class DispatchHistory {

    private final AttemptRepository attempts;
    private final OutboxRepository outbox;

    private final DispatchProperties props;

    DispatchHistory(AttemptRepository attempts, OutboxRepository outbox, DispatchProperties props) {
        this.attempts = attempts;
        this.outbox = outbox;
        this.props = props;
    }

    /** How long an ACCEPTED task may wait for its result before it counts as overdue (spec §7.3, §10.1). */
    public java.time.Duration resultTimeout() {
        return props.resultTimeout();
    }

    @Transactional(readOnly = true)
    public List<AttemptRecord> attempts(UUID taskId) {
        return attempts.forTask(taskId);
    }

    /** Attempt count and last error for many tasks in one query (the problem queue page); a task without attempts is absent. */
    @Transactional(readOnly = true)
    public java.util.Map<UUID, AttemptSummary> attemptSummaries(java.util.Collection<UUID> taskIds) {
        return attempts.summaries(taskIds);
    }

    @Transactional(readOnly = true)
    public Optional<Instant> firstAttemptAt(UUID taskId) {
        return attempts.firstStartedAt(taskId);
    }

    /** The planned time of the next attempt; empty when nothing is planned (final task, manual close verdict known). */
    @Transactional(readOnly = true)
    public Optional<Instant> nextAttemptAt(UUID taskId) {
        return outbox.findActive(taskId).filter(r -> r.state() == OutboxRow.State.PENDING).map(OutboxRow::nextAttemptAt);
    }

    @Transactional(readOnly = true)
    public boolean attemptInFlight(UUID taskId) {
        return outbox.findActive(taskId).filter(r -> r.state() == OutboxRow.State.IN_FLIGHT).isPresent();
    }

    /**
     * @throws ApiException 409 {@code ATTEMPT_IN_FLIGHT} (spec §4.3): the running attempt will show its outcome in the history
     *
     * <p><b>Call it under the task lock</b> (PR6: inside the transaction of the manual retry, after
     * {@code Tasks.lock}). Called before the lock it is only a hint: a dispatcher may claim the record right after the check,
     * and the operator would get 200 instead of 409. The listener never touches an in-flight record, so the race is
     * harmless for correctness, only for the answer.
     */
    @Transactional(readOnly = true)
    public void requireNoAttemptInFlight(UUID taskId) {
        if (attemptInFlight(taskId)) {
            throw ApiException.conflict("ATTEMPT_IN_FLIGHT", "An attempt is in progress; its outcome will appear in the history");
        }
    }
}
