package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.dispatch.DispatchHistory;
import dev.exchangehub.app.inbound.InboundMessages;
import dev.exchangehub.app.tasks.ResultOutcome;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.Tasks;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The {@code TaskDetails} of the contract: what the operator sees about one task, and which actions the server will accept for it. */
@Component
class TaskCard {

    private final Tasks tasks;
    private final DispatchHistory history;
    private final AuditLog audit;
    private final InboundMessages inbound;

    TaskCard(Tasks tasks, DispatchHistory history, AuditLog audit, InboundMessages inbound) {
        this.tasks = tasks;
        this.history = history;
        this.audit = audit;
        this.inbound = inbound;
    }

    /** The task as the problem queue and the card show it ({@code TaskView}). */
    Map<String, Object> view(Task t) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", t.id());
        view.put("operationType", t.operationType().name());
        view.put("reference", t.reference());
        view.put("amount", t.amount() == null ? null : t.amount().toPlainString());
        view.put("comment", t.comment());
        view.put("initiator", t.initiator());
        view.put("state", t.state().name());
        view.put("userStatus", tasks.userStatus(t));
        view.put("attentionRequired", t.attentionRequired());
        view.put("discrepancy", t.discrepancy());
        view.put("rejectionAcknowledgedByInitiator", t.rejectionAckByInitiator());
        view.put("rejectionAcknowledgedByOperator", t.rejectionAckByOperator());
        view.put("resultCode", t.resultCode());
        view.put("resultMessage", t.resultMessage());
        view.put("completedAt", t.completedAt());
        view.put("createdAt", t.createdAt());
        view.put("updatedAt", t.updatedAt());
        view.put("version", t.version());
        view.put("demoScenario", t.demoScenario());
        return view;
    }

    /** @param operator false for the read-only supervisor: no actions are offered */
    Map<String, Object> of(Task t, boolean operator) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("task", view(t));
        out.put("operationKey", t.operationKey());
        out.put("lastSequence", t.lastSequence());
        out.put("nextAttemptAt", history.nextAttemptAt(t.id()).orElse(null));
        out.put("firstAttemptAt", history.firstAttemptAt(t.id()).orElse(null));
        out.put("closeReason", t.closeReason());
        out.put("externalVerdict", t.externalVerdict() == null ? null : t.externalVerdict().name());
        if (t.externalResultOutcome() != null) {
            Map<String, Object> external = new LinkedHashMap<>();
            external.put("outcome", t.externalResultOutcome().name());
            external.put("resultCode", t.externalResultCode());
            external.put("receivedAt", t.externalResultReceivedAt());
            out.put("externalResult", external);
        } else {
            out.put("externalResult", null);
        }
        out.put("allowedActions", operator ? allowedActions(t) : List.of());
        out.put("attempts", history.attempts(t.id()));
        out.put("inboundMessages", inbound.forTask(t.id()));
        out.put("audit", audit.forTask(t.id()));
        return out;
    }

    /** Mirrors the transitions the server accepts (T12-T15, T19, T20); the server checks them again on every call. */
    static List<String> allowedActions(Task t) {
        List<String> a = new ArrayList<>();
        TaskState s = t.state();
        if (s == TaskState.PENDING_DISPATCH || s == TaskState.OUTCOME_UNKNOWN || s == TaskState.ACCEPTED) {
            a.add("RETRY");
            a.add("CLOSE_MANUALLY");
        }
        boolean unresolvedResult = s == TaskState.CLOSED_MANUALLY && t.discrepancy() && t.externalResultOutcome() != null;
        if (unresolvedResult) {
            a.add("ACCEPT_EXTERNAL_RESULT");
            if (t.externalResultOutcome() == ResultOutcome.FAILED) {
                a.add("KEEP_CLOSED");
            }
        }
        if (s.isFinal() && t.discrepancy()) {
            a.add("ACKNOWLEDGE_DISCREPANCY");
        }
        if (s == TaskState.REJECTED && !t.rejectionAckByOperator()) {
            a.add("ACKNOWLEDGE_REJECTION");
        }
        return a;
    }
}
