package dev.exchangehub.app.tasks;

/** How an external message reached us: a signed callback (has a stored raw inbound record) or a status check / reconciliation. */
public enum MessageSource {
    CALLBACK, STATUS_CHECK
}
