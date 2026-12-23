package dev.exchangehub.app.reconciliation;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.IdGenerator;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reconciliation (spec §8, D07). A run asks the external system for everything in scope <em>outside</em> any transaction
 * and stores the result at the end in one; if the external system cannot answer, nothing is stored. An action re-asks
 * the external system, then, in one transaction that starts with the task lock, checks that nothing changed (task
 * version and what the external system says), applies the action through {@link TaskStateMachine} /
 * {@link ExternalMessages}, resolves the item and audits it.
 */
@Service
class Reconciliations {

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

    Reconciliations(Tasks tasks, ExternalStatuses statuses, TaskStateMachine machine, ExternalMessages messages,
                    ReconciliationRepository repo, AuditLog audit, IdGenerator ids, Clock clock, PlatformTransactionManager txm) {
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

    ReconciliationViews.Run run(String actor) {
        Instant started = clock.instant();
        List<Task> scope = tasks.reconciliationScope(started.minus(FINAL_WINDOW), MAX_TASKS);
        Map<UUID, Operation> external = statuses.batch(scope.stream().map(Task::id).toList()); // 503: nothing stored
        UUID runId = ids.next();
        // one query for the whole scope, outside the writing transaction
        Set<String> acknowledged = repo.acknowledgedFingerprints(scope.stream().map(Task::id).toList());
        return tx.execute(s -> {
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
            repo.insertRun(runId, started, clock.instant(), actor, scope.size(), scope.size() - differing);
            items.forEach(repo::insertItem);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("runId", runId);
            d.put("checked", scope.size());
            d.put("items", items.size());
            audit.record(AuditEntry.of(actor, "RECONCILIATION_RUN").withDetails(d));
            return view(repo.latestRun().orElseThrow());
        });
    }

    ReconciliationViews.Run latest() {
        return tx.execute(s -> view(repo.latestRun().orElseThrow(() -> ApiException.notFound("No reconciliation run yet"))));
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
        return new ReconciliationViews.Run(r.id(), r.startedAt(), r.finishedAt(), r.startedBy(), r.checked(), r.matched(),
                repo.items(r.id()).stream().map(Reconciliations::item).toList());
    }

    private static ReconciliationViews.Item item(ItemRow i) {
        return new ReconciliationViews.Item(i.id(), i.taskId(), i.type(), i.ourState(), i.externalState(), i.taskVersion(),
                i.externalExecutionCount(), i.suggestedActions(), i.resolvedAction(), i.resolvedBy(), i.resolvedAt());
    }
}
