package dev.exchangehub.emulator.delivery;

import org.springframework.stereotype.Component;

/**
 * Delivers due outbound messages (PROGRESS / RESULT / garbage) to the configured callback URL, signing every
 * attempt anew (spec §6.2). Called by the scheduler in production and directly by tests.
 *
 * <p>Phase 2 skeleton: not implemented yet.
 */
@Component
public class DeliveryWorker {

    /** @return number of messages delivered or given up in this pass */
    public int runOnce() {
        return 0;
    }
}
