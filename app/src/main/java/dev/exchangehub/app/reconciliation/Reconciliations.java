package dev.exchangehub.app.reconciliation;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.common.WorkGate;
import dev.exchangehub.app.dispatch.ExternalStatuses;
import dev.exchangehub.app.dispatch.ExternalStatuses.Operation;
import dev.exchangehub.app.reconciliation.DiscrepancyClassifier.Action;
import dev.exchangehub.app.reconciliation.DiscrepancyClassifier.Finding;
import dev.exchangehub.app.reconciliation.ReconciliationRepository.ItemRow;
import dev.exchangehub.app.reconciliation.ReconciliationRepository.RunRow;
import dev.exchangehub.app.tasks.ApplyOutcome;
import dev.exchangehub.app.tasks.ExternalMessage;
import dev.exchangehub.app.tasks.ExternalMessages;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.Tasks;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reconciliation (spec §8, D07). A run is a background job (H30): {@link #start} records it as running and returns; the job asks the
 * external system for everything in scope <em>outside</em> any transaction and stores the findings at the end in one. If the external
 * system cannot answer, the run ends as FAILED with the reason, nothing is compared. An action re-asks
 * the external system, then, in one transaction that starts with the task lock, checks that nothing changed (task
 * version and what the external system says), applies the action through {@link TaskStateMachine} /
 * {@link ExternalMessages}, resolves the item and audits it.
 */
@Service
class Reconciliations {

    private static final Logger LOG = LoggerFactory.getLogger(Reconciliations.class);
    /** Key of the database-wide guard (session advisory lock) that lets one run exist at a time. */
    static final long LOCK_KEY = 0x4548_5245_434F_4E01L;
    /** Why a run that was going when its process died is FAILED (shown to the operator as is). */
    static final String RESTARTED = "процесс перезапущен";
    static final int MAX_TASKS = 10_000;
    static final Duration FINAL_WINDOW = Duration.ofHours(24);

    private final Tasks tasks;
    private final ExternalStatuses statuses;
    private final TaskStateMachine machine;
    private final ExternalMessages messages;
    private final ReconciliationRepository repo;
    private final AuditLog audit;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final DataSource dataSource;
    private final WorkGate gate;
    private final Executor executor;

    Reconciliations(Tasks tasks, ExternalStatuses statuses, TaskStateMachine machine, ExternalMessages messages,
                    ReconciliationRepository repo, AuditLog audit, IdGenerator ids, Clock clock, PlatformTransactionManager txm, DataSource dataSource, WorkGate gate,
                    @Qualifier("reconciliationExecutor") Executor executor) {
        this.dataSource = dataSource;
        this.gate = gate;
        this.executor = executor;
        this.tasks = tasks;
        this.statuses = statuses;
        this.machine = machine;
        this.messages = messages;
        this.repo = repo;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    /**
     * Starts a run in the background (H30) and returns it as RUNNING. One run at a time across instances: the guard is a session
     * advisory lock of the database, held on a connection of its own for as long as the job lives, so a process that dies lets go of
     * it by itself (no flag to forget, no schema). Whoever gets the lock knows that every run without an end was left by a dead job.
     */
    ReconciliationViews.Run start(String actor) {
        if (!gate.isOpen()) {
            throw ApiException.conflict("DEMO_SEED_RUNNING", "The demo data is still being loaded; a reconciliation now would report false discrepancies. Try again when /actuator/health is UP.");
        }
        Connection guard = tryLock();
        if (guard == null) {
            throw running();
        }
        UUID runId = ids.next();
        Instant started = clock.instant();
        boolean handedOver = false;
        try {
            RunRow row = tx.execute(s -> {
                repo.unfinishedRuns().forEach(this::interrupt); // we hold the guard: nobody is running them
                repo.insertRun(runId, started, null, "RUNNING", null, actor, 0, 0);
                return repo.latestRun().orElseThrow();
            });
            try {
                executor.execute(() -> job(runId, actor, started, guard));
                handedOver = true;
            } catch (RuntimeException e) { // e.g. the executor is shut down
                fail(runId, actor, text(e));
                throw e;
            }
            return view(row);
        } finally {
            if (!handedOver) {
                unlock(guard);
            }
        }
    }

    /** The job (its own thread): ask the external system outside any transaction, store everything at the end in one; a failure ends the run as FAILED. */
    private void job(UUID runId, String actor, Instant started, Connection guard) {
        try {
            List<Task> scope = tasks.reconciliationScope(started.minus(FINAL_WINDOW), MAX_TASKS);
            Map<UUID, Operation> external = statuses.batch(scope.stream().map(Task::id).toList()); // unavailable: the run fails, nothing is stored
            // one query for the whole scope, outside the writing transaction
            Set<String> acknowledged = repo.acknowledgedFingerprints(scope.stream().map(Task::id).toList());
            tx.executeWithoutResult(s -> {
                List<ItemRow> items = new ArrayList<>();
                int differing = 0;
                for (Task t : scope) {
                    Operation op = external.get(t.id());
                    boolean any = false;
                    for (Finding f : DiscrepancyClassifier.classify(t, op)) {
                        String ext = op == null ? null : op.state().name();
                        Integer cnt = op == null ? null : op.executionCount();
                        if (acknowledged.contains(ReconciliationRepository.taskFingerprint(t.id(), DiscrepancyClassifier.fingerprint(f.type().name(), t.state().name(), ext, cnt)))) {
                            continue; // the operator acknowledged exactly this evidence; new evidence is a new row
                        }
                        any = true;
                        items.add(new ItemRow(ids.next(), runId, t.id(), f.type().name(), t.state().name(), ext, cnt, t.version(),
                                f.suggested().stream().map(Enum::name).toList(), null, null, null));
                    }
                    if (any) {
                        differing++;
                    }
                }
                items.forEach(repo::insertItem);
                if (!repo.completeRun(runId, clock.instant(), scope.size(), scope.size() - differing)) {
                    throw new IllegalStateException("the run was finished by somebody else");
                }
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("runId", runId);
                d.put("checked", scope.size());
                d.put("items", items.size());
                audit.record(AuditEntry.of(actor, "RECONCILIATION_RUN").withDetails(d));
            });
        } catch (Throwable e) {
            LOG.error("Reconciliation run {} failed", runId, e);
            fail(runId, actor, text(e));
        } finally {
            unlock(guard);
        }
    }

    /** Ends the run as FAILED with the reason (column), plus an audit entry as history; never throws. */
    private void fail(UUID runId, String actor, String reason) {
        try {
            tx.executeWithoutResult(s -> failNow(runId, actor, reason));
        } catch (RuntimeException e) {
            LOG.error("Could not record the failure of reconciliation run {} ({}): {}", runId, reason, e.toString());
        }
    }

    private void failNow(UUID runId, String actor, String reason) {
        if (repo.failRun(runId, clock.instant(), reason)) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("runId", runId);
            audit.record(AuditEntry.of(actor, "RECONCILIATION_FAILED").withReason(reason).withDetails(d));
        }
    }

    private void interrupt(RunRow stale) {
        failNow(stale.id(), "system:reconciliation", RESTARTED);
    }

    /** At start-up: a run without an end whose guard nobody holds was cut off by a crash or a restart. */
    @EventListener(ApplicationReadyEvent.class)
    void finishInterruptedRuns() {
        try {
            Connection guard = tryLock();
            if (guard == null) {
                return; // another instance is really running one
            }
            try {
                tx.executeWithoutResult(s -> repo.unfinishedRuns().forEach(this::interrupt));
            } finally {
                unlock(guard);
            }
        } catch (RuntimeException e) {
            LOG.warn("Could not check for interrupted reconciliation runs: {}", e.toString());
        }
    }

    private ApiException running() {
        ApiException e = ApiException.conflict("RECONCILIATION_RUNNING", "A reconciliation is already running; wait for it to finish.");
        repo.unfinishedRuns().stream().findFirst().ifPresent(r -> e.with("runId", r.id()).with("startedAt", r.startedAt()).with("startedBy", r.startedBy()));
        return e;
    }

    /** @return a connection that holds the guard, or null when somebody else holds it */
    private Connection tryLock() {
        Connection c = null;
        try {
            c = dataSource.getConnection();
            try (PreparedStatement st = c.prepareStatement("select pg_try_advisory_lock(?)")) {
                st.setLong(1, LOCK_KEY);
                try (ResultSet rs = st.executeQuery()) {
                    if (rs.next() && rs.getBoolean(1)) {
                        return c;
                    }
                }
            }
            c.close();
            return null;
        } catch (SQLException e) {
            if (c != null) {
                try {
                    c.close();
                } catch (SQLException ignored) {
                    // the original error is the one that matters
                }
            }
            throw new IllegalStateException("cannot take the reconciliation guard", e);
        }
    }

    private void unlock(Connection c) {
        boolean released = false;
        try (PreparedStatement st = c.prepareStatement("select pg_advisory_unlock(?)")) {
            st.setLong(1, LOCK_KEY);
            st.execute();
            released = true;
        } catch (SQLException e) {
            LOG.error("Could not release the reconciliation guard, ending its session: {}", e.toString());
        } finally {
            try {
                if (!released) {
                    c.abort(Runnable::run); // the physical session ends, and with it the session lock
                }
            } catch (SQLException ignored) {
                // nothing else to do
            }
            try {
                c.close(); // always: the pool takes the slot back and drops an aborted connection (review #5032701169)
            } catch (SQLException ignored) {
                // nothing else to do
            }
        }
    }

    private static String text(Throwable e) {
        String t = e instanceof ApiException a ? a.getMessage() : e.toString();
        return t.length() > 500 ? t.substring(0, 500) : t;
    }

    /** H31: the last completed run with its items, and beside it the newer attempt (going or failed) if there is one. */
    ReconciliationViews.State latest() {
        return tx.execute(s -> {
            RunRow completed = repo.lastCompletedRun().orElse(null);
            RunRow newest = repo.latestRun().orElse(null);
            if (newest != null && "COMPLETED".equals(newest.status()) && (completed == null || !completed.id().equals(newest.id()))) {
                completed = newest; // a run completed between the two reads
            }
            ReconciliationViews.Attempt attempt = newest == null || "COMPLETED".equals(newest.status()) ? null
                    : new ReconciliationViews.Attempt(newest.id(), newest.status(), newest.startedAt(), newest.finishedAt(), newest.startedBy(), newest.failure());
            return new ReconciliationViews.State(completed == null ? null : view(completed), attempt);
        });
    }

    ReconciliationViews.Item act(String actor, UUID itemId, String actionName, Long expectedVersion, String comment) {
        ItemRow first = repo.findItem(itemId).orElseThrow(() -> ApiException.notFound("Reconciliation item not found"));
        Action action = parseAction(actionName);
        if (first.resolved()) {
            throw already(first);
        }
        if (action == Action.ACKNOWLEDGE && (comment == null || comment.isBlank())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "A comment is required",
                    List.of(new ApiException.FieldError("comment", "must not be blank")));
        }
        Operation op = statuses.single(first.taskId()).orElse(null); // fresh, before anything is changed
        return tx.execute(s -> {
            Task t = tasks.lock(first.taskId()).orElseThrow(() -> ApiException.notFound("Task not found"));
            ItemRow item = repo.findItem(itemId).orElseThrow();
            if (item.resolved()) {
                throw already(item);
            }
            if (!item.suggestedActions().contains(action.name())) {
                throw ApiException.conflict("INVALID_TRANSITION", "Action " + action + " is not offered for " + item.type());
            }
            boolean stillThere = DiscrepancyClassifier.classify(t, op).stream().anyMatch(f -> f.type().name().equals(item.type()));
            if (t.version() != expectedVersion || t.version() != item.taskVersion() || !stillThere || !sameExternal(item, op)) {
                throw ApiException.conflict("RECONCILIATION_STALE", "The task or the external state changed since the row was produced; run the reconciliation again");
            }
            perform(actor, action, t, op, expectedVersion, comment);
            Instant at = clock.instant();
            if (!repo.resolve(itemId, action.name(), actor, at, comment)) {
                throw already(repo.findItem(itemId).orElseThrow());
            }
            Task after = tasks.find(t.id()).orElseThrow();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("itemId", itemId);
            d.put("runId", item.runId());
            d.put("type", item.type());
            d.put("action", action.name());
            d.put("externalState", op == null ? null : op.state().name());
            if (action == Action.OPEN_DISCREPANCY_RESOLUTION) {
                d.put("note", "row closed, nothing resolved on the task: resolve the stored result in the task card (T14/T15)");
            }
            audit.record(AuditEntry.of(actor, "RECONCILIATION_ACTION").withTask(t.id()).withStates(t.state().name(), after.state().name())
                    .withReason(comment).withDetails(d));
            return item(repo.findItem(itemId).orElseThrow());
        });
    }

    private void perform(String actor, Action action, Task t, Operation op, long version, String comment) {
        switch (action) {
            case RETRY_SEND -> machine.fire(t.id(), TaskTransition.EXTERNAL_FORGOT_OPERATION,
                    TransitionRequest.by(actor).expectedVersion(version).reason(comment));
            case APPLY_EXTERNAL_STATE -> {
                if (!op.executed()) {
                    machine.fire(t.id(), TaskTransition.ACCEPTANCE_CONFIRMED,
                            TransitionRequest.by(actor).expectedVersion(version).reason(comment));
                    return;
                }
                ExternalMessage m = op.resultMessage(actor)
                        .orElseThrow(() -> ApiException.conflict("RECONCILIATION_STALE", "The external system has no result to apply yet"));
                ApplyOutcome out = messages.apply(m);
                if (out != ApplyOutcome.APPLIED && out != ApplyOutcome.RECORDED_DISCREPANCY) {
                    throw ApiException.conflict("RECONCILIATION_STALE", "The external result was not applied: " + out);
                }
            }
            case ACKNOWLEDGE -> {
                if (!t.state().isFinal()) {
                    throw ApiException.conflict("INVALID_TRANSITION", "ACKNOWLEDGE applies only to COMPLETED and REJECTED tasks");
                }
                // spec §8: the flag is raised first (reason "reconciliation"), then T19 with the operator comment; both are in the history
                if (!t.discrepancy()) {
                    machine.fire(t.id(), TaskTransition.DISCREPANCY_FLAGGED, TransitionRequest.by(actor).expectedVersion(version).reason("reconciliation"));
                }
                machine.fire(t.id(), TaskTransition.DISCREPANCY_RESOLVED, TransitionRequest.by(actor).reason(comment));
            }
            case OPEN_DISCREPANCY_RESOLUTION -> {
                if (!t.discrepancy()) {
                    throw ApiException.conflict("INVALID_TRANSITION", "The task has no open discrepancy to resolve in its card");
                }
                // nothing changes on the task: the stored result is resolved in the task card (T14/T15)
            }
        }
    }

    private static boolean sameExternal(ItemRow item, Operation op) {
        if (op == null) {
            return item.externalState() == null;
        }
        return op.state().name().equals(item.externalState())
                && java.util.Objects.equals(op.executionCount(), item.externalExecutionCount());
    }

    private static Action parseAction(String s) {
        try {
            return Action.valueOf(s);
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Unknown action",
                    List.of(new ApiException.FieldError("action", "unknown action")));
        }
    }

    private static ApiException already(ItemRow i) {
        return ApiException.conflict("ALREADY_RESOLVED", "Already resolved by " + i.resolvedBy() + " (" + i.resolvedAction() + ")");
    }

    private ReconciliationViews.Run view(RunRow r) {
        List<ReconciliationViews.Item> items = "COMPLETED".equals(r.status()) ? repo.items(r.id()).stream().map(Reconciliations::item).toList() : List.of();
        return new ReconciliationViews.Run(r.id(), r.status(), r.failure(), r.startedAt(), r.finishedAt(), r.startedBy(), r.checked(), r.matched(), items);
    }

    private static ReconciliationViews.Item item(ItemRow i) {
        return new ReconciliationViews.Item(i.id(), i.taskId(), i.type(), i.ourState(), i.externalState(), i.taskVersion(),
                i.externalExecutionCount(), i.suggestedActions(), i.resolvedAction(), i.resolvedBy(), i.resolvedAt());
    }
}
