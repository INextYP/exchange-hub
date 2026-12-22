package dev.exchangehub.app.dispatch;

import java.time.Instant;

/**
 * The shared "the external system does not accept our client token" alarm (H11, contract {@code IntegrationStatus}).
 * {@code waitingTasks} is the number of tasks whose last attempt was refused for that reason; they keep retrying.
 */
public record IntegrationStatus(boolean clientTokenRejected, Instant since, Instant lastRejectedAt, Integer lastHttpStatus,
                                int waitingTasks) {

    public static IntegrationStatus ok() {
        return new IntegrationStatus(false, null, null, null, 0);
    }
}
