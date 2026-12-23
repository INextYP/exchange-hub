package dev.exchangehub.app.tasks;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Immutable snapshot of a task row. {@code id} is also the external {@code operationKey} (ADR-0003). */
public record Task(
        UUID id, UUID initiatorId, String initiator, UUID idempotencyKey, String contentHash,
        OperationType operationType, String reference, BigDecimal amount, String comment,
        TaskState state, long version,
        boolean attentionRequired, Instant attentionSince, boolean discrepancy,
        boolean rejectionAckByInitiator, boolean rejectionAckByOperator,
        Integer lastSequence, Instant firstAttemptAt, Instant acceptedAt, Instant completedAt,
        ResultOutcome resultOutcome, String resultCode, String resultMessage, String rejectionReason,
        String closeReason, String closedBy, Instant closedAt,
        ExternalVerdict externalVerdict, ResultOutcome externalResultOutcome, String externalResultCode,
        Instant externalResultReceivedAt, boolean confirmedAfterManualClose,
        Instant createdAt, Instant updatedAt, String demoScenario) {

    /** A task that no demo scenario created. */
    public Task(UUID id, UUID initiatorId, String initiator, UUID idempotencyKey, String contentHash,
        OperationType operationType, String reference, BigDecimal amount, String comment,
        TaskState state, long version,
        boolean attentionRequired, Instant attentionSince, boolean discrepancy,
        boolean rejectionAckByInitiator, boolean rejectionAckByOperator,
        Integer lastSequence, Instant firstAttemptAt, Instant acceptedAt, Instant completedAt,
        ResultOutcome resultOutcome, String resultCode, String resultMessage, String rejectionReason,
        String closeReason, String closedBy, Instant closedAt,
        ExternalVerdict externalVerdict, ResultOutcome externalResultOutcome, String externalResultCode,
        Instant externalResultReceivedAt, boolean confirmedAfterManualClose,
        Instant createdAt, Instant updatedAt) {
        this(id, initiatorId, initiator, idempotencyKey, contentHash, operationType, reference, amount, comment, state, version,
                attentionRequired, attentionSince, discrepancy, rejectionAckByInitiator, rejectionAckByOperator, lastSequence,
                firstAttemptAt, acceptedAt, completedAt, resultOutcome, resultCode, resultMessage, rejectionReason, closeReason,
                closedBy, closedAt, externalVerdict, externalResultOutcome, externalResultCode, externalResultReceivedAt,
                confirmedAfterManualClose, createdAt, updatedAt, null);
    }

    public UUID operationKey() {
        return id;
    }
}
