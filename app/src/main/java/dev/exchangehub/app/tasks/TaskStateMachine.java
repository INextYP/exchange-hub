package dev.exchangehub.app.tasks;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.audit.AuditRecord;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.tasks.internal.TaskRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only place that changes the state or the flags of a task (spec §4). Each call locks the row, checks the version
 * and the allowed source state, writes the new values with an optimistic {@code version} guard, records the audit entry
 * and publishes {@link TaskTransitioned}, all in the caller's transaction (D07).
 */
@Service
public class TaskStateMachine {

    private static final Set<TaskTransition> REASON_REQUIRED = Set.of(TaskTransition.CLOSED_BY_OPERATOR,
            TaskTransition.EXTERNAL_RESULT_ACCEPTED, TaskTransition.KEPT_CLOSED, TaskTransition.DISCREPANCY_RESOLVED,
            TaskTransition.REJECTION_ACKNOWLEDGED_BY_OPERATOR);

    /** Shown to a person whose click lost to somebody else's (two operators on one task, H17). */
    static final String STALE_DETAIL = "Задание уже изменилось: обновите карточку и повторите действие";

    private final TaskRepository repo;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    TaskStateMachine(TaskRepository repo, AuditLog audit, ApplicationEventPublisher events, Clock clock) {
        this.repo = repo;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /**
     * T1: creates the task in {@code PENDING_DISPATCH}. Idempotent on (initiator, idempotency key) through a unique
     * constraint, not check-then-insert (D01, spec §4.3).
     *
     * @return the new task, or empty when the key already exists (the caller then reads the existing task)
     */
    @Transactional
    public Optional<Task> create(NewTask n) {
        Instant now = clock.instant();
        if (!repo.insertIfAbsent(n, now)) {
            return Optional.empty();
        }
        Task task = repo.find(n.id()).orElseThrow();
        Map<String, Object> details = new LinkedHashMap<>(Map.of("transition", "T1", "operationType", n.operationType().name(), "reference", n.reference()));
        if (n.demoScenario() != null) {
            details.put("scenarioId", n.demoScenario());
            details.put("owner", n.initiatorName());
        }
        audit.record(AuditEntry.of(n.auditActor(), TaskTransition.CREATED.name()).withTask(n.id())
                .withStates(null, TaskState.PENDING_DISPATCH.name()).withDetails(details));
        events.publishEvent(new TaskTransitioned(TaskTransition.CREATED, null, TaskState.PENDING_DISPATCH, task, n.auditActor(), now));
        return Optional.of(task);
    }

    /**
     * Applies a transition to an existing task. Transitions caused by an external message
     * ({@link TaskTransition#messageDriven()}) are refused here with {@link IllegalArgumentException}: they go through
     * {@link ExternalMessages#apply}, the single entry point (ADR-0001, H06).
     *
     * @throws ApiException 404 NOT_FOUND, 409 STALE_VERSION, 409 INVALID_TRANSITION, 422 VALIDATION_FAILED (missing
     *                      comment), 422 KEEP_CLOSED_NOT_ALLOWED (T15 over a succeeded result)
     */
    @Transactional
    public Task fire(UUID taskId, TaskTransition transition, TransitionRequest rq) {
        if (transition.messageDriven()) {
            throw new IllegalArgumentException(transition + " is driven by an external message; use ExternalMessages.apply");
        }
        return doFire(taskId, transition, rq);
    }

    /** Message-driven transitions; called by {@link ExternalMessages} only (package-private on purpose). */
    @Transactional
    Task fireForMessage(UUID taskId, TaskTransition transition, TransitionRequest rq) {
        if (!transition.messageDriven()) {
            throw new IllegalArgumentException(transition + " is not message-driven; use fire");
        }
        return doFire(taskId, transition, rq);
    }

    private Task doFire(UUID taskId, TaskTransition transition, TransitionRequest rq) {
        Task t = repo.lock(taskId).orElseThrow(() -> ApiException.notFound("Task not found"));
        if (rq.expectedVersion != null && rq.expectedVersion != t.version()) {
            throw ApiException.conflict("STALE_VERSION", STALE_DETAIL);
        }
        if (!transition.allowedFrom().contains(t.state())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Transition " + transition + " is not allowed from " + t.state());
        }
        if (REASON_REQUIRED.contains(transition) && (rq.reason == null || rq.reason.isBlank())) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED",
                    "A comment is required", List.of(new ApiException.FieldError("comment", "must not be blank")));
        }
        Instant now = clock.instant();
        TaskState to = transition.fixedTarget() != null ? transition.fixedTarget() : t.state();
        Map<String, Object> c = new LinkedHashMap<>();
        Map<String, Object> cleared = null;

        switch (transition) {
            case SUBMIT_ACCEPTED, ACCEPTANCE_CONFIRMED, PROGRESS_ACCEPTED -> {
                c.put("accepted_at", TaskRepository.ts(now));
                clearAttention(c);
            }
            case SUBMIT_REJECTED -> {
                c.put("rejection_reason", firstNonBlank(rq.reason, rq.resultMessage, rq.resultCode));
                c.put("result_code", rq.resultCode);
                c.put("result_message", rq.resultMessage);
                if (rq.discrepancy) {
                    c.put("discrepancy", true);
                }
                clearAttention(c);
            }
            case RESULT_SUCCEEDED -> {
                c.put("completed_at", TaskRepository.ts(now));
                putResult(c, ResultOutcome.SUCCEEDED, rq);
                clearAttention(c);
            }
            case RESULT_FAILED -> {
                putResult(c, ResultOutcome.FAILED, rq);
                c.put("rejection_reason", firstNonBlank(rq.resultMessage, rq.resultCode, "external system reported failure"));
                clearAttention(c);
            }
            case RESULT_AFTER_CLOSE -> {
                c.put("discrepancy", true);
                c.put("external_verdict", ExternalVerdict.RESULT_RECEIVED.name());
                putExternalResult(c, rq, now);
            }
            case RESULT_CONFLICTS_WITH_FINAL -> {
                c.put("discrepancy", true);
                putExternalResult(c, rq, now); // the operator must see what the external system actually said (T19)
            }
            case CLOSED_BY_OPERATOR -> {
                c.put("close_reason", rq.reason);
                c.put("closed_by", rq.actor);
                c.put("closed_at", TaskRepository.ts(now));
                c.put("external_verdict", ExternalVerdict.UNKNOWN.name());
                clearAttention(c);
                if (t.discrepancy()) {
                    c.put("discrepancy", false); // H09: the close with a reason is the operator's decision
                    cleared = whyDiscrepancyWasRaised(taskId);
                }
            }
            case EXTERNAL_RESULT_ACCEPTED -> {
                requireStoredExternalResult(t);
                boolean ok = t.externalResultOutcome() == ResultOutcome.SUCCEEDED;
                to = ok ? TaskState.COMPLETED : TaskState.REJECTED;
                c.put("discrepancy", false);
                c.put("result_outcome", t.externalResultOutcome().name());
                c.put("result_code", t.externalResultCode());
                c.put("confirmed_after_manual_close", true);
                if (ok) {
                    c.put("completed_at", TaskRepository.ts(t.externalResultReceivedAt()));
                } else {
                    c.put("rejection_reason", firstNonBlank(t.externalResultCode(), "result received after manual close"));
                }
            }
            case KEPT_CLOSED -> {
                requireStoredExternalResult(t);
                if (t.externalResultOutcome() == ResultOutcome.SUCCEEDED) {
                    throw ApiException.unprocessable("KEEP_CLOSED_NOT_ALLOWED",
                            "The external system executed the operation; the state must reflect it (D06)");
                }
                c.put("discrepancy", false);
            }
            case EXTERNAL_FORGOT_OPERATION, DISCREPANCY_FLAGGED -> c.put("discrepancy", true);
            case CLOSE_CONFIRMED_NOT_FOUND -> c.put("external_verdict", ExternalVerdict.NOT_FOUND.name());
            case REJECTION_ACKNOWLEDGED_BY_INITIATOR -> c.put("rejection_ack_by_initiator", true);
            case REJECTION_ACKNOWLEDGED_BY_OPERATOR -> c.put("rejection_ack_by_operator", true);
            case DISCREPANCY_RESOLVED -> {
                if (!t.discrepancy()) {
                    throw ApiException.conflict("INVALID_TRANSITION", "The task has no discrepancy to resolve");
                }
                c.put("discrepancy", false);
            }
            case ATTENTION_RAISED -> {
                if (t.attentionRequired()) {
                    throw ApiException.conflict("INVALID_TRANSITION", "Attention is already raised");
                }
                c.put("attention_required", true);
                c.put("attention_since", TaskRepository.ts(rq.attentionSince != null ? rq.attentionSince : now));
            }
            default -> { /* T4, T5, T10a, T11a, T12, sequence-only: no field changes besides the common ones */ }
        }
        if (to != t.state()) {
            c.put("state", to.name());
        }
        if (rq.sequence != null) {
            c.put("last_sequence", rq.sequence);
        }
        c.put("updated_at", TaskRepository.ts(now));

        if (!repo.update(taskId, t.version(), transition.bumpsVersion(), c)) {
            throw ApiException.conflict("STALE_VERSION", STALE_DETAIL);
        }
        Task after = repo.find(taskId).orElseThrow();

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("transition", transition.specId());
        details.put("version", after.version());
        if (rq.sequence != null) {
            details.put("sequence", rq.sequence);
        }
        if (rq.resultOutcome != null) {
            details.put("resultOutcome", rq.resultOutcome.name());
        }
        if (rq.resultCode != null) {
            details.put("resultCode", rq.resultCode);
        }
        if (rq.resultMessage != null) {
            details.put("resultMessage", rq.resultMessage);
        }
        if (after.discrepancy() != t.discrepancy()) {
            details.put("discrepancy", after.discrepancy());
        }
        if (cleared != null) {
            details.put("discrepancyCleared", cleared);
        }
        audit.record(AuditEntry.of(rq.actor, transition.name()).withTask(taskId)
                .withStates(t.state().name(), after.state().name()).withReason(rq.reason)
                .withAttempt(rq.attemptId).withMessage(rq.messageId).withDetails(details));
        events.publishEvent(new TaskTransitioned(transition, t.state(), after.state(), after, rq.actor, now));
        return after;
    }

    /** The audit entry that raised the flag (latest one that set {@code discrepancy=true}), so clearing leaves a trace. */
    private Map<String, Object> whyDiscrepancyWasRaised(UUID taskId) {
        List<AuditRecord> trail = audit.forTask(taskId);
        for (int i = trail.size() - 1; i >= 0; i--) {
            AuditRecord r = trail.get(i);
            if (r.details() != null && Boolean.TRUE.equals(r.details().get("discrepancy"))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("auditId", r.id());
                m.put("action", r.action());
                m.put("at", r.at().toString());
                m.put("actor", r.actor());
                m.put("reason", r.reason());
                return m;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", "UNKNOWN"); // flag without a recorded cause (e.g. seeded data): still say it was cleared
        return m;
    }

    private static void requireStoredExternalResult(Task t) {
        if (!t.discrepancy() || t.externalResultOutcome() == null) {
            throw ApiException.conflict("INVALID_TRANSITION", "There is no unresolved external result for this task");
        }
    }

    private static void clearAttention(Map<String, Object> c) {
        c.put("attention_required", false);
        c.put("attention_since", null);
    }

    private static void putExternalResult(Map<String, Object> c, TransitionRequest rq, Instant now) {
        c.put("external_result_outcome", rq.resultOutcome.name());
        c.put("external_result_code", rq.resultCode);
        c.put("external_result_received_at", TaskRepository.ts(now));
    }

    private static void putResult(Map<String, Object> c, ResultOutcome outcome, TransitionRequest rq) {
        c.put("result_outcome", outcome.name());
        c.put("result_code", rq.resultCode);
        c.put("result_message", rq.resultMessage);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }
}
