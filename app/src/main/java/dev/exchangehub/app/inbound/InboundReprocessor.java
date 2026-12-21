package dev.exchangehub.app.inbound;

import org.springframework.stereotype.Component;

/**
 * Re-processes inbound messages stuck in RECEIVED (crash between raw save and apply, spec §7.5).
 *
 * <p>Phase 2 skeleton: not implemented yet (red acceptance suite).
 */
@Component
public class InboundReprocessor {

    /** @return number of messages re-processed */
    public int runOnce() {
        return 0;
    }
}
