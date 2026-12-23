package dev.exchangehub.app.dispatch;

import org.springframework.stereotype.Component;

/**
 * A switch the dispatcher asks before it claims anything. Open by default. The demo seed closes it from the moment its bean is
 * created (before the scheduler starts) and opens it when the seed is finished, skipped or failed, so that the dispatcher never
 * touches a half-seeded task: a status check that reaches the emulator before the seeded operation does would be answered
 * "not found" and turn a healthy task into a discrepancy (review PR8 #5030728438, H29). It is an event, not a delay.
 */
@Component
public class DispatchGate {

    private volatile boolean open = true;
    private volatile String seedFailure;

    /** The demo seed failed: the reason (and how to recover) is shown in the integration status of the operator UI. */
    public void fail(String reasonAndRecovery) {
        seedFailure = reasonAndRecovery;
    }

    /** @return null unless the demo seed failed */
    public String seedFailure() {
        return seedFailure;
    }

    /** From now on {@link Dispatcher#runOnce()} claims nothing until {@link #release()}. */
    public void close() {
        open = false;
    }

    public void release() {
        open = true;
    }

    public boolean isOpen() {
        return open;
    }
}
