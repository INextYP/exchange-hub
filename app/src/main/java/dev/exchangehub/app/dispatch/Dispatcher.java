package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.common.RandomSource;
import dev.exchangehub.app.tasks.ExternalMessage;
import dev.exchangehub.app.tasks.ExternalMessages;
import dev.exchangehub.app.tasks.ExternalVerdict;
import dev.exchangehub.app.tasks.MessageKind;
import dev.exchangehub.app.tasks.MessageSource;
import dev.exchangehub.app.tasks.ResultOutcome;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.Tasks;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Outbox dispatcher (spec §7.4, D03, D05, D07). {@link #runOnce()} is called by the scheduler in production and directly
 * by tests; any number of instances and threads may run it against one database.
 *
 * <p>One record per pass of the loop: <b>transaction 1</b> claims it ({@code FOR UPDATE SKIP LOCKED}, lease, attempt row,
 * commit); the <b>HTTP call</b> happens outside any transaction; <b>transaction 2</b> locks the task, checks that this
 * worker still holds the lease, writes the outcome of the attempt and fires the transition. A worker that dies in between
 * leaves a record whose lease expires; the next claim turns that into {@code OUTCOME_UNKNOWN} and a status request, so a
 * submit is never repeated blindly.
 */
@Component
public class Dispatcher {

    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);
    private static final String ACTOR = AttemptRepository.ACTOR;

    private final OutboxRepository outbox;
    private final AttemptRepository attempts;
    private final EmulatorClient client;
    private final Tasks tasks;
    private final TaskStateMachine machine;
    private final ExternalMessages messages;
    private final DispatchProperties props;
    private final DispatchFaultInjector faults;
    private final Clock clock;
    private final RandomSource random;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final String workerId;

    Dispatcher(OutboxRepository outbox, AttemptRepository attempts, EmulatorClient client, Tasks tasks, TaskStateMachine machine,
               ExternalMessages messages, DispatchProperties props, DispatchFaultInjector faults, Clock clock,
               RandomSource random, IdGenerator ids, PlatformTransactionManager txManager) {
        this.outbox = outbox;
        this.attempts = attempts;
        this.client = client;
        this.tasks = tasks;
        this.machine = machine;
        this.messages = messages;
        this.props = props;
        this.faults = faults;
        this.clock = clock;
        this.random = random;
        this.ids = ids;
        this.tx = new TransactionTemplate(txManager);
        this.workerId = "dispatcher-" + ids.next();
    }

    /** What transaction 1 hands over to the call: the record as claimed, the task and the new attempt. */
    private record Claim(OutboxRow row, long version, Task task, UUID attemptId, Instant startedAt, boolean skipped) {
        static Claim skip() {
            return new Claim(null, 0, null, null, null, true);
        }
    }

    /**
     * Claims and handles ready outbox records, one after another, up to the batch size.
     *
     * <p>A failure while handling one record (a bug, a database error, a simulated crash) is logged and abandons only that
     * record: it stays {@code IN_FLIGHT} and is recovered by lease expiry.
     *
     * @return number of outbox records processed in this pass
     */
    public int runOnce() {
        int processed = 0;
        for (int i = 0; i < props.batchSize(); i++) {
            Claim claim;
            try {
                claim = tx.execute(status -> claim());
            } catch (RuntimeException e) {
                log.warn("claim failed, retrying on the next pass: {}", e.toString());
                break;
            }
            if (claim == null) {
                break;
            }
            if (claim.skipped()) {
                continue;
            }
            processed++;
            try {
                handle(claim);
            } catch (RuntimeException e) {
                log.warn("handling of task {} abandoned, the lease will expire: {}", claim.task().id(), e.toString());
            }
        }
        return processed;
    }

    // ---- transaction 1: claim -----------------------------------------------------------------------------

    private Claim claim() {
        Instant now = clock.instant();
        OutboxRow row = outbox.claimCandidate(now).orElse(null);
        if (row == null) {
            return null;
        }
        Task task = tasks.find(row.taskId()).orElseThrow();
        boolean leaseExpired = row.state() == OutboxRow.State.IN_FLIGHT;
        UUID expiredAttempt = leaseExpired ? attempts.expireInFlight(row.id(), now).orElse(null) : null;

        OutboxRow.Kind kind = row.kind();
        if (!worthDoing(kind, task)) {
            outbox.cancel(row.id(), now); // the task moved on without the outbox hearing about it: nothing left to do
            return Claim.skip();
        }
        String trigger = row.trigger();
        if (leaseExpired) {
            trigger = "LEASE_EXPIRED";
            if (kind == OutboxRow.Kind.SUBMIT) {
                // the submit may have reached the external system: never send it again before asking (D03, T4)
                machine.fire(task.id(), TaskTransition.OUTCOME_BECAME_UNKNOWN, TransitionRequest.by(ACTOR)
                        .reason("lease expired").attempt(expiredAttempt));
                kind = OutboxRow.Kind.STATUS_CHECK;
                task = tasks.find(task.id()).orElseThrow();
            }
        }
        UUID attemptId = ids.next();
        attempts.start(attemptId, task.id(), row.id(), kind, trigger, now);
        long version = outbox.markClaimed(row.id(), kind, trigger, workerId, now.plus(props.lease()), now);
        return new Claim(new OutboxRow(row.id(), row.taskId(), kind, OutboxRow.State.IN_FLIGHT, trigger, row.attempts() + 1,
                row.consecutiveFailures(), row.nextAttemptAt(), now.plus(props.lease()), workerId, version), version, task, attemptId, now, false);
    }

    private static boolean worthDoing(OutboxRow.Kind kind, Task task) {
        return switch (kind) {
            case SUBMIT -> task.state() == TaskState.PENDING_DISPATCH;
            case STATUS_CHECK -> task.state() == TaskState.OUTCOME_UNKNOWN || task.state() == TaskState.ACCEPTED
                    || task.state() == TaskState.CLOSED_MANUALLY && task.externalVerdict() == ExternalVerdict.UNKNOWN;
        };
    }

    // ---- the call and transaction 2 -----------------------------------------------------------------------

    private void handle(Claim c) {
        UUID taskId = c.task().id();
        faults.at(DispatchFaultInjector.Point.AFTER_CLAIM, taskId);
        CallResult result = c.row().kind() == OutboxRow.Kind.SUBMIT
                ? client.submit(c.task(), c.attemptId())
                : client.status(taskId, c.attemptId());
        faults.at(DispatchFaultInjector.Point.AFTER_CALL, taskId);
        tx.executeWithoutResult(status -> record(c, result));
    }

    private void record(Claim c, CallResult result) {
        Instant now = clock.instant();
        Task task = tasks.lock(c.task().id()).orElseThrow(); // task first, then outbox: the order of every transition
        Integer http = result instanceof CallResult.Response r ? r.status() : null;

        if (!outbox.lockOwned(c.row().id(), workerId, c.version())) {
            // someone else took the record over or it was cancelled: the outcome is history, the state is not touched
            attempts.finish(c.attemptId(), now, "LEASE_LOST", http, "LEASE_LOST", describe(result), null);
            return;
        }
        boolean fits = c.row().kind() == OutboxRow.Kind.SUBMIT
                ? task.state() == TaskState.PENDING_DISPATCH
                : worthDoing(OutboxRow.Kind.STATUS_CHECK, task);
        if (!fits) {
            attempts.finish(c.attemptId(), now, "DISCARDED_TASK_FINAL", http, null, describe(result), null);
            outbox.finish(c.row().id(), now);
            return;
        }
        if (c.row().kind() == OutboxRow.Kind.SUBMIT) {
            recordSubmit(c, task, result, now, http);
        } else {
            recordStatus(c, task, result, now, http);
        }
    }

    // ---- submit -------------------------------------------------------------------------------------------

    private void recordSubmit(Claim c, Task task, CallResult result, Instant now, Integer http) {
        UUID attemptId = c.attemptId();
        int failures = c.row().consecutiveFailures() + 1;
        switch (SubmitOutcomeClassifier.classify(result)) {
            case ACCEPTED, DUPLICATE_ACCEPTED -> {
                boolean duplicate = SubmitOutcomeClassifier.classify(result) == SubmitOutcomeClassifier.Class.DUPLICATE_ACCEPTED;
                attempts.finish(attemptId, now, duplicate ? "DUPLICATE_ACCEPTED" : "ACCEPTED", http, null, null, null);
                outbox.finish(c.row().id(), now);
                machine.fire(task.id(), TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by(ACTOR).attempt(attemptId));
            }
            case TRANSIENT -> {
                Instant next = now.plus(pause(failures, result));
                attempts.finish(attemptId, now, "TRANSIENT_ERROR", http, errorClass(result), describe(result), next);
                outbox.reschedule(c.row().id(), OutboxRow.Kind.SUBMIT, next, failures, describe(result), now);
                raiseAttentionIfDue(task.id(), now, false);
            }
            case CONFIGURATION_ERROR -> {
                Instant next = now.plus(pause(failures, result));
                attempts.finish(attemptId, now, "TRANSIENT_ERROR", http, "CONFIGURATION", describe(result), next);
                outbox.reschedule(c.row().id(), OutboxRow.Kind.SUBMIT, next, failures, describe(result), now);
                raiseAttentionIfDue(task.id(), now, true); // retrying cannot help until someone fixes the credentials
            }
            case OUTCOME_UNKNOWN -> {
                // the request may have been executed: from now on only a status request, never a blind re-send
                Instant next = now.plus(pause(failures, result));
                attempts.finish(attemptId, now, "OUTCOME_UNKNOWN", http, errorClass(result), describe(result), next);
                outbox.reschedule(c.row().id(), OutboxRow.Kind.STATUS_CHECK, next, failures, describe(result), now);
                machine.fire(task.id(), TaskTransition.OUTCOME_BECAME_UNKNOWN, TransitionRequest.by(ACTOR).attempt(attemptId)
                        .reason(describe(result)));
                raiseAttentionIfDue(task.id(), now, false);
            }
            case PERMANENT -> {
                CallResult.Response r = (CallResult.Response) result;
                attempts.finish(attemptId, now, "PERMANENT_ERROR", http, r.problemCode(), describe(result), null);
                outbox.finish(c.row().id(), now);
                TransitionRequest rq = TransitionRequest.by(ACTOR).attempt(attemptId).result(null, r.problemCode(), r.problemDetail());
                if (r.status() == 409) {
                    rq.withDiscrepancy(); // the key exists there with other content: the operator must look (T7)
                }
                machine.fire(task.id(), TaskTransition.SUBMIT_REJECTED, rq);
            }
        }
    }

    // ---- status check -------------------------------------------------------------------------------------

    private void recordStatus(Claim c, Task task, CallResult result, Instant now, Integer http) {
        UUID attemptId = c.attemptId();
        int failures = c.row().consecutiveFailures() + 1;
        switch (StatusOutcomeClassifier.classify(result)) {
            case RESULT -> {
                ExternalMessage m = resultMessage(task.id(), (CallResult.Response) result);
                if (m == null) { // 200 with a latestResult we cannot read: an integration error, not "nothing there"
                    stillWaiting(c, task, now, "STATUS_ERROR", http, "BAD_STATUS_BODY", "unreadable latestResult", failures, result, true);
                    return;
                }
                attempts.finish(attemptId, now, "RESULT_FOUND", http, null, null, null);
                messages.apply(m); // the single entry point: duplicates and stale results are decided there (ADR-0001)
                Task after = tasks.find(task.id()).orElseThrow();
                if (after.state().isFinal() || after.state() == TaskState.CLOSED_MANUALLY && after.externalVerdict() == ExternalVerdict.RESULT_RECEIVED) {
                    outbox.finish(c.row().id(), now);
                } else {
                    Instant next = now.plus(pause(failures, result));
                    outbox.reschedule(c.row().id(), OutboxRow.Kind.STATUS_CHECK, next, failures, "result not applied", now);
                }
            }
            case FOUND -> {
                if (task.state() == TaskState.OUTCOME_UNKNOWN) {
                    attempts.finish(attemptId, now, "FOUND", http, null, null, null);
                    outbox.finish(c.row().id(), now);
                    machine.fire(task.id(), TaskTransition.ACCEPTANCE_CONFIRMED, TransitionRequest.by(ACTOR).attempt(attemptId));
                } else {
                    stillWaiting(c, task, now, "FOUND", http, null, null, failures, result, false); // T16
                }
            }
            case NOT_FOUND -> {
                attempts.finish(attemptId, now, "NOT_FOUND", http, null, null, null);
                outbox.finish(c.row().id(), now);
                TransitionRequest rq = TransitionRequest.by(ACTOR).attempt(attemptId);
                switch (task.state()) {
                    // the external system does not know the operation: sending it is safe (T5)
                    case OUTCOME_UNKNOWN -> machine.fire(task.id(), TaskTransition.STATUS_NOT_FOUND_RESUBMIT, rq);
                    // it knew it and forgot (T17): discrepancy plus a new submit, double execution is impossible
                    case ACCEPTED -> machine.fire(task.id(), TaskTransition.EXTERNAL_FORGOT_OPERATION,
                            rq.reason("the external system does not know an operation it had accepted"));
                    default -> machine.fire(task.id(), TaskTransition.CLOSE_CONFIRMED_NOT_FOUND, rq); // T17a
                }
            }
            case TRANSIENT ->
                    stillWaiting(c, task, now, "TRANSIENT_ERROR", http, errorClass(result), describe(result), failures, result, false);
            case REQUEST_ERROR ->
                    stillWaiting(c, task, now, "STATUS_ERROR", http, errorClass(result), describe(result), failures, result, true);
        }
    }

    /** T16: no definite answer yet. Plan the next status request; {@code attentionNow} flags an integration error at once. */
    private void stillWaiting(Claim c, Task task, Instant now, String outcome, Integer http, String errorClass, String detail,
                              int failures, CallResult result, boolean attentionNow) {
        Instant next = now.plus(pause(failures, result));
        attempts.finish(c.attemptId(), now, outcome, http, errorClass, detail, next);
        outbox.reschedule(c.row().id(), OutboxRow.Kind.STATUS_CHECK, next, failures, detail, now);
        raiseAttentionIfDue(task.id(), now, attentionNow);
    }

    private static ExternalMessage resultMessage(UUID taskId, CallResult.Response r) {
        try {
            JsonNode latest = r.body().get("latestResult");
            return new ExternalMessage(UUID.fromString(latest.get("messageId").asString()), taskId, latest.get("sequence").asInt(),
                    MessageKind.RESULT, ResultOutcome.valueOf(latest.get("outcome").asString()),
                    text(latest, "resultCode"), text(latest, "message"), MessageSource.STATUS_CHECK, null, ACTOR);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asString() : null;
    }

    // ---- pause and attention ------------------------------------------------------------------------------

    private Duration pause(int failures, CallResult result) {
        Integer retryAfter = result instanceof CallResult.Response r && r.status() == 429 ? r.retryAfterSeconds() : null;
        return Backoff.delay(failures, props.backoffBase(), props.backoffCap(), random.nextDouble(), retryAfter);
    }

    /**
     * Raises the attention flag (spec §4.1) when the problem has lasted longer than {@code attentionAfter}: counted from the
     * first attempt while sending, from {@code acceptedAt + resultTimeout} while waiting for a result. Retries go on regardless.
     */
    private void raiseAttentionIfDue(UUID taskId, Instant now, boolean immediately) {
        Task t = tasks.find(taskId).orElseThrow();
        if (t.attentionRequired()) {
            return;
        }
        Instant since;
        switch (t.state()) {
            case PENDING_DISPATCH, OUTCOME_UNKNOWN -> since = attempts.firstStartedAt(taskId).orElse(now);
            case ACCEPTED -> since = t.acceptedAt() == null ? now : t.acceptedAt().plus(props.resultTimeout());
            default -> { return; } // final, or closed by hand: nobody is waiting for the dispatcher
        }
        if (immediately || !now.isBefore(since.plus(props.attentionAfter()))) {
            machine.fire(taskId, TaskTransition.ATTENTION_RAISED,
                    TransitionRequest.by(ACTOR).attentionSince(immediately ? now : since).reason(immediately
                            ? "integration error: the request is refused" : "no progress for " + props.attentionAfter()));
        }
    }

    // ---- descriptions -------------------------------------------------------------------------------------

    private static String errorClass(CallResult r) {
        return switch (r) {
            case CallResult.NotSent n -> "NOT_SENT";
            case CallResult.NoAnswer n -> "NO_ANSWER";
            case CallResult.Response h -> h.problemCode() != null ? h.problemCode() : "HTTP_" + h.status();
        };
    }

    private static String describe(CallResult r) {
        return switch (r) {
            case CallResult.NotSent n -> n.error();
            case CallResult.NoAnswer n -> n.error();
            case CallResult.Response h -> "HTTP " + h.status() + (h.problemDetail() != null ? ": " + h.problemDetail() : "");
        };
    }
}
