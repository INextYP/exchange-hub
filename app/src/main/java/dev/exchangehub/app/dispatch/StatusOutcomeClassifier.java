package dev.exchangehub.app.dispatch;

/** Classification of the answer to {@code GET /operations/{key}} (spec §7.1, second table). Stub: the red tests come first. */
final class StatusOutcomeClassifier {

    enum Class { RESULT, FOUND, NOT_FOUND, TRANSIENT, REQUEST_ERROR }

    private StatusOutcomeClassifier() { }

    static Class classify(CallResult r) {
        throw new UnsupportedOperationException("not implemented");
    }
}
