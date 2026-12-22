package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.dispatch.DispatchHistory;
import dev.exchangehub.app.dispatch.IntegrationHealth;
import dev.exchangehub.app.dispatch.IntegrationStatus;
import dev.exchangehub.app.inbound.InboundMessages;
import dev.exchangehub.app.inbound.SignatureRejections;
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
 * attempts is how the dispatcher's behaviour is observed; and {@code GET /api/operator/integration-status} (H11). Still
 * missing against the contract: {@code task.timeline} (optional), {@code inboundMessages} (PR5) and
 * {@code allowedActions} (PR6 with the actions themselves).
 */
@RestController
@RequestMapping("/api/operator")
class OperatorTaskController {

    private final Tasks tasks;
    private final DispatchHistory history;
    private final AuditLog audit;
    private final IntegrationHealth integration;
    private final InboundMessages inbound;
    private final SignatureRejections rejections;

    OperatorTaskController(Tasks tasks, DispatchHistory history, AuditLog audit, IntegrationHealth integration,
                           InboundMessages inbound, SignatureRejections rejections) {
        this.tasks = tasks;
        this.history = history;
        this.audit = audit;
        this.integration = integration;
        this.inbound = inbound;
        this.rejections = rejections;
    }

    /** One shared alarm instead of one per task while the external system rejects our client token (H11). */
    @GetMapping("/integration-status")
    IntegrationStatusView integrationStatus() {
        IntegrationStatus t = integration.status();
        return new IntegrationStatusView(t.clientTokenRejected(), t.since(), t.lastRejectedAt(), t.lastHttpStatus(), t.waitingTasks(),
                rejections.snapshot());
    }

    /**
     * {@code IntegrationStatus} of the contract: the client-token alarm comes from {@code dispatch}, the count of refused
     * inbound messages (H14) from {@code inbound}; {@code operator} is the module that may depend on both, so it assembles them
     * and neither of the two has to know the other. Flat JSON: the token fields stay where they were.
     */
    record IntegrationStatusView(boolean clientTokenRejected, java.time.Instant since, java.time.Instant lastRejectedAt,
                                 Integer lastHttpStatus, int waitingTasks, SignatureRejections.Snapshot inboundSignatureRejections) { }

    @GetMapping("/tasks/{taskId}")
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

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("task", view);
        out.put("operationKey", t.operationKey());
        out.put("lastSequence", t.lastSequence());
        out.put("nextAttemptAt", history.nextAttemptAt(taskId).orElse(null));
        out.put("firstAttemptAt", history.firstAttemptAt(taskId).orElse(null));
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
        out.put("allowedActions", List.of());
        out.put("attempts", history.attempts(taskId));
        out.put("inboundMessages", inbound.forTask(taskId));
        out.put("audit", audit.forTask(taskId));
        return out;
    }
}
