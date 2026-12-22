package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.dispatch.DispatchHistory;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.Tasks;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/operator/tasks/{taskId}}: the read side of the task card, pulled forward from PR6 because the history of
 * attempts is how the dispatcher's behaviour is observed. Still missing against the contract: {@code task.userStatus} and
 * {@code timeline}, {@code inboundMessages} (PR5) and {@code allowedActions} (PR6 with the actions themselves).
 */
@RestController
@RequestMapping("/api/operator/tasks")
class OperatorTaskController {

    private final Tasks tasks;
    private final DispatchHistory history;
    private final AuditLog audit;

    OperatorTaskController(Tasks tasks, DispatchHistory history, AuditLog audit) {
        this.tasks = tasks;
        this.history = history;
        this.audit = audit;
    }

    @GetMapping("/{taskId}")
    Map<String, Object> details(@PathVariable UUID taskId) {
        Task t = tasks.find(taskId).orElseThrow(() -> ApiException.notFound("Task not found"));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", t.id());
        view.put("operationType", t.operationType().name());
        view.put("reference", t.reference());
        view.put("amount", t.amount() == null ? null : t.amount().toPlainString());
        view.put("comment", t.comment());
        view.put("initiator", t.initiator());
        view.put("state", t.state().name());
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

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("task", view);
        out.put("operationKey", t.operationKey());
        out.put("lastSequence", t.lastSequence());
        out.put("nextAttemptAt", history.nextAttemptAt(taskId).orElse(null));
        out.put("firstAttemptAt", history.firstAttemptAt(taskId).orElse(null));
        out.put("closeReason", t.closeReason());
        out.put("externalVerdict", t.externalVerdict() == null ? null : t.externalVerdict().name());
        out.put("allowedActions", List.of());
        out.put("attempts", history.attempts(taskId));
        out.put("inboundMessages", List.of());
        out.put("audit", audit.forTask(taskId));
        return out;
    }
}
