package dev.exchangehub.app.dispatch;

import org.springframework.stereotype.Component;

/**
 * Outbox dispatcher (spec §7.4). {@link #runOnce()} claims ready outbox records (FOR UPDATE SKIP LOCKED + lease),
 * calls the external system and records outcomes. Called by the scheduler in production and directly by tests.
 *
 * <p>Phase 2 skeleton: not implemented yet (red acceptance suite).
 */
@Component
public class Dispatcher {

    /** @return number of outbox records processed in this pass */
    public int runOnce() {
        return 0;
    }
}
