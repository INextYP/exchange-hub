package dev.exchangehub.app.inbound;

/**
 * Test hook, no-op in production. {@code AFTER_RAW_SAVE}: a process crash after the raw message was saved and before it is
 * applied (B1). {@code IN_APPLY}: the apply step fails inside its transaction (H15: answered 2xx, retried, then quarantined).
 */
public interface InboundFaultInjector {

    enum Point {
        AFTER_RAW_SAVE,
        IN_APPLY
    }

    void at(Point point);

    InboundFaultInjector NONE = point -> { };
}
