package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.StartupFailure;
import dev.exchangehub.app.dispatch.IntegrationHealth;
import dev.exchangehub.app.dispatch.IntegrationStatus;
import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.identity.Role;
import dev.exchangehub.app.inbound.SignatureRejections;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.Tasks;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/operator/tasks/{taskId}} (the task card, see {@link TaskCard}) and {@code GET /api/operator/integration-status} (H11).
 * Still missing against the contract: {@code task.timeline} (optional).
 */
@RestController
@RequestMapping("/api/operator")
class OperatorTaskController {

    private final Tasks tasks;
    private final TaskCard card;
    private final IntegrationHealth integration;
    private final StartupFailure startupFailure;
    private final SignatureRejections rejections;

    OperatorTaskController(Tasks tasks, TaskCard card, IntegrationHealth integration, SignatureRejections rejections,
                           StartupFailure startupFailure) {
        this.startupFailure = startupFailure;
        this.tasks = tasks;
        this.card = card;
        this.integration = integration;
        this.rejections = rejections;
    }

    /** One shared alarm instead of one per task while the external system rejects our client token (H11). */
    @GetMapping("/integration-status")
    IntegrationStatusView integrationStatus() {
        return new IntegrationStatusView(integration.status(), rejections.snapshot(), startupFailure.message());
    }

    /**
     * {@code IntegrationStatus} of the contract: the client-token alarm comes from {@code dispatch}, the count of refused
     * inbound messages (H14) from {@code inbound}; {@code operator} is the module that may depend on both, so it assembles them
     * and neither of the two has to know the other. Flat JSON: the token fields stay where they were.
     */
    record IntegrationStatusView(@com.fasterxml.jackson.annotation.JsonUnwrapped IntegrationStatus token,
                                 SignatureRejections.Snapshot inboundSignatureRejections, String demoSeedFailure) { }

    @GetMapping("/tasks/{taskId}")
    Map<String, Object> details(Authentication auth, @PathVariable UUID taskId) {
        Task t = tasks.find(taskId).orElseThrow(() -> ApiException.notFound("Task not found"));
        return card.of(t, CurrentUser.of(auth).role() == Role.OPERATOR);
    }
}
