package dev.exchangehub.app.inbound;

/** Test hook: simulate a failure after the raw message was saved and before it is applied (B1). No-op in production. */
public interface InboundFaultInjector {

    enum Point {
        AFTER_RAW_SAVE
    }

    void at(Point point);

    InboundFaultInjector NONE = point -> { };
}
