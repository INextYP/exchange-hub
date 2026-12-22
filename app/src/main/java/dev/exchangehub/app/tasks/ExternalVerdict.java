package dev.exchangehub.app.tasks;

/** What the external system says about a manually closed task (spec §7.6). */
public enum ExternalVerdict {
    UNKNOWN, NOT_FOUND, RESULT_RECEIVED
}
