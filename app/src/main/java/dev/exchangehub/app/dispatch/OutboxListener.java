package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.TaskTransitioned;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Keeps the outbox in step with the task (spec §4.2 "side effects", D07). It is a plain synchronous
 * {@code @EventListener}: it runs inside the transaction of the transition, so the task change and the outbox change
 * commit or roll back together. It must never become an {@code @ApplicationModuleListener} (that fires after commit).
 *
 * <p>The dispatcher closes its own record before it fires a transition, so for dispatcher-made transitions the
 * "cancel the active record" step here finds nothing; for transitions caused by someone else (a pushed result, an
 * operator) it cancels a record that a worker may be holding; that worker then finds the record cancelled and closes its
 * attempt with DISCARDED_TASK_FINAL if the task has ended (S-D03-2), otherwise with LEASE_LOST.
 */
@Component
class OutboxListener {

    private final OutboxRepository outbox;
    private final DispatchProperties props;
    private final Clock clock;
    private final IdGenerator ids;

    OutboxListener(OutboxRepository outbox, DispatchProperties props, Clock clock, IdGenerator ids) {
        this.outbox = outbox;
        this.props = props;
        this.clock = clock;
        this.ids = ids;
    }

    @EventListener
    void on(TaskTransitioned e) {
        Instant now = clock.instant();
        Task task = e.task();
        switch (e.transition()) {
            case CREATED -> add(task, OutboxRow.Kind.SUBMIT, now, "AUTO", 0, now);
            case SUBMIT_ACCEPTED, ACCEPTANCE_CONFIRMED, PROGRESS_ACCEPTED ->
                    replace(task, OutboxRow.Kind.STATUS_CHECK, now.plus(props.resultTimeout()), "RESULT_TIMEOUT", false, now);
            case STATUS_NOT_FOUND_RESUBMIT, EXTERNAL_FORGOT_OPERATION ->
                    replace(task, OutboxRow.Kind.SUBMIT, now, "AUTO", true, now);
            case SUBMIT_REJECTED, RESULT_SUCCEEDED, RESULT_FAILED, RESULT_AFTER_CLOSE, CLOSE_CONFIRMED_NOT_FOUND ->
                    outbox.cancelActive(task.id(), now);
            case CLOSED_BY_OPERATOR -> closed(task, now);
            case MANUAL_RETRY -> manualRetry(task, now);
            default -> { /* T4, T16-like loops, flags, acknowledgements: the outbox is not affected */ }
        }
    }

    private void add(Task task, OutboxRow.Kind kind, Instant due, String trigger, int failures, Instant now) {
        outbox.insert(ids.next(), task.id(), kind, due, trigger, failures, now);
    }

    /**
     * Cancels the active record and plans a new one. {@code carryFailures}: the pause counter moves on to the new record
     * (T5/T17: a submit that keeps timing out while the status check says "unknown" must keep backing off, not restart at 1 s).
     */
    private void replace(Task task, OutboxRow.Kind kind, Instant due, String trigger, boolean carryFailures, Instant now) {
        int failures = carryFailures ? outbox.lockActive(task.id()).map(OutboxRow::consecutiveFailures).orElse(0) : 0;
        outbox.cancelActive(task.id(), now);
        add(task, kind, due, trigger, failures, now);
    }

    /** T13: sending stops at once, status checks go on until the external system answers definitely (D06). */
    private void closed(Task task, Instant now) {
        Optional<OutboxRow> active = outbox.lockActive(task.id());
        if (active.isPresent() && active.get().kind() == OutboxRow.Kind.STATUS_CHECK) {
            return;
        }
        // a SUBMIT may still be on its way (in flight): look only after it could have landed
        Instant due = active.filter(r -> r.state() == OutboxRow.State.IN_FLIGHT).isPresent() ? now.plus(props.lease()) : now;
        replace(task, OutboxRow.Kind.STATUS_CHECK, due, "AUTO", false, now);
    }

    /** T12: the record is made due now. A record that is in flight is left alone: that attempt is the retry. */
    private void manualRetry(Task task, Instant now) {
        OutboxRow.Kind kind = task.state() == TaskState.PENDING_DISPATCH ? OutboxRow.Kind.SUBMIT : OutboxRow.Kind.STATUS_CHECK;
        Optional<OutboxRow> active = outbox.lockActive(task.id());
        if (active.isEmpty()) {
            add(task, kind, now, "MANUAL", 0, now);
        } else if (active.get().state() == OutboxRow.State.PENDING) {
            outbox.makeDue(active.get().id(), now, "MANUAL", now);
        }
    }
}
