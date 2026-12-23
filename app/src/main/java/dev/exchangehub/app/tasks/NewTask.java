package dev.exchangehub.app.tasks;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Input of transition T1. {@code contentHash} is computed from the normalized content by the caller of the module.
 * {@code actor} is who the creation audit entry names; null means the initiator. {@code demoScenario} marks a task
 * created by a demo scenario button (H22): the initiator owns it, the operator who pressed the button is the actor.
 */
public record NewTask(UUID id, UUID initiatorId, String initiatorName, UUID idempotencyKey, String contentHash,
                      OperationType operationType, String reference, BigDecimal amount, String comment,
                      String actor, String demoScenario) {

    /** A task the initiator created themselves. */
    public NewTask(UUID id, UUID initiatorId, String initiatorName, UUID idempotencyKey, String contentHash,
                   OperationType operationType, String reference, BigDecimal amount, String comment) {
        this(id, initiatorId, initiatorName, idempotencyKey, contentHash, operationType, reference, amount, comment, null, null);
    }

    /** The name written to the audit entry of the creation. */
    public String auditActor() {
        return actor == null ? initiatorName : actor;
    }
}
