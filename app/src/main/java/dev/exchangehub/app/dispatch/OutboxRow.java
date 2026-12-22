package dev.exchangehub.app.dispatch;

import java.time.Instant;
import java.util.UUID;

/** A row of {@code dispatch_outbox}. */
record OutboxRow(UUID id, UUID taskId, Kind kind, State state, String trigger, int attempts, int consecutiveFailures,
                 Instant nextAttemptAt, Instant leaseUntil, String leaseOwner, long version) {

    enum Kind { SUBMIT, STATUS_CHECK }

    enum State { PENDING, IN_FLIGHT, DONE, CANCELLED }
}
