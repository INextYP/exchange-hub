package dev.exchangehub.app.tasks;

import java.util.UUID;

/**
 * A message from the external system after parsing and schema validation. {@code source} says how it arrived:
 * {@code CALLBACK} requires {@code inboundId} (the stored raw record), {@code STATUS_CHECK} (latestResult of a status
 * request, reconciliation) must have none. The database enforces the same rule on {@code processed_message}.
 */
public record ExternalMessage(UUID messageId, UUID operationKey, int sequence, MessageKind kind, ResultOutcome outcome,
                              String resultCode, String message, MessageSource source, UUID inboundId, String actor) {

    public ExternalMessage {
        if (kind == MessageKind.RESULT && outcome == null) {
            throw new IllegalArgumentException("RESULT requires an outcome");
        }
        if ((source == MessageSource.STATUS_CHECK) != (inboundId == null)) {
            throw new IllegalArgumentException("inboundId must be set for CALLBACK and empty for STATUS_CHECK");
        }
    }
}
