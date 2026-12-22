package dev.exchangehub.app.tasks;

import java.util.UUID;

/**
 * A message from the external system after parsing and schema validation (push, {@code latestResult} of a status
 * request, reconciliation). {@code inboundId} links the stored raw message when there is one (null for pull).
 */
public record ExternalMessage(UUID messageId, UUID operationKey, int sequence, MessageKind kind, ResultOutcome outcome,
                              String resultCode, String message, UUID inboundId, String actor) {

    public ExternalMessage {
        if (kind == MessageKind.RESULT && outcome == null) {
            throw new IllegalArgumentException("RESULT requires an outcome");
        }
    }
}
