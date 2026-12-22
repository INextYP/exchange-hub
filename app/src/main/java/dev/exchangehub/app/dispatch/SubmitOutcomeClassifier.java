package dev.exchangehub.app.dispatch;

/** Classification of the answer to {@code POST /operations} (spec §7.1, first table). Stub: the red tests come first. */
final class SubmitOutcomeClassifier {

    enum Class { ACCEPTED, DUPLICATE_ACCEPTED, TRANSIENT, OUTCOME_UNKNOWN, PERMANENT, CONFIGURATION_ERROR }

    private SubmitOutcomeClassifier() { }

    static Class classify(CallResult r) {
        throw new UnsupportedOperationException("not implemented");
    }
}
