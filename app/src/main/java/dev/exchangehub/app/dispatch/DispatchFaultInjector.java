package dev.exchangehub.app.dispatch;

import java.util.UUID;

/**
 * Test hook to simulate a crash in the middle of dispatching (spec §7.4 p.7). No-op in production.
 * An implementation may throw to abort processing at the given point.
 */
public interface DispatchFaultInjector {

    enum Point {
        /** after transaction 1 (claim + lease + attempt row), before the HTTP call */
        AFTER_CLAIM,
        /** after the HTTP call returned, before transaction 2 records the outcome */
        AFTER_CALL
    }

    void at(Point point, UUID taskId);

    DispatchFaultInjector NONE = (point, taskId) -> { };
}
