package dev.exchangehub.app.dispatch;

/** Classification of the answer to {@code GET /operations/{key}} (spec §7.1, second table). */
final class StatusOutcomeClassifier {

    enum Class {
        /** 200 whose {@code latestResult} is a RESULT: applied through the single entry point (T8/T9/T11). */
        RESULT,
        /** 200 without a result: the operation is known (T6 or T16). */
        FOUND,
        /** 404: the external system does not know the operation (T5, T17, T17a). */
        NOT_FOUND,
        /** No connection, timeout, 5xx, 429, 408: no answer yet (T16, pause). */
        TRANSIENT,
        /** Other 4xx (not 401/403): an integration error; T16 plus an attention flag at once. */
        REQUEST_ERROR,
        /** 401/403: our own client token is rejected (H11); retried, shared alarm instead of a per-task flag. */
        CONFIGURATION_ERROR
    }

    private StatusOutcomeClassifier() { }

    static Class classify(CallResult r) {
        return switch (r) {
            case CallResult.NotSent n -> Class.TRANSIENT;
            case CallResult.NoAnswer n -> Class.TRANSIENT;
            case CallResult.Response h -> byStatus(h);
        };
    }

    private static Class byStatus(CallResult.Response h) {
        int s = h.status();
        if (s == 200) {
            return isResult(h) ? Class.RESULT : Class.FOUND;
        }
        if (s == 404) {
            return Class.NOT_FOUND;
        }
        if (s == 401 || s == 403) {
            return Class.CONFIGURATION_ERROR;
        }
        if (s == 429 || s == 408 || s >= 500) {
            return Class.TRANSIENT;
        }
        return Class.REQUEST_ERROR;
    }

    static boolean isResult(CallResult.Response h) {
        var latest = h.body() == null ? null : h.body().get("latestResult");
        return latest != null && latest.hasNonNull("kind") && "RESULT".equals(latest.get("kind").asString());
    }
}
