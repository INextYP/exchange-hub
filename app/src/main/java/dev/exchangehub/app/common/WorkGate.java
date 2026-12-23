package dev.exchangehub.app.common;

import org.springframework.stereotype.Component;

/**
 * A switch that background work over tasks asks before it starts: the dispatcher before it claims anything, reconciliation before
 * it starts a run. Open by default. Whoever loads data that must be complete first (today the demo seed) closes it from the creation
 * of its bean (before the scheduler starts) and opens it when it is finished, skipped or failed, so that nothing touches a
 * half-loaded task: a status check that reaches the emulator before the seeded operation does would be answered "not found" and
 * turn a healthy task into a discrepancy (review PR8 #5030728438, H29). It is an event, not a delay. The module that closes the gate
 * is not known here; why it failed is in {@link StartupFailure}.
 */
@Component
public class WorkGate {

    private volatile boolean open = true;

    /** From now on gated work does not start until {@link #release()}. */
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
