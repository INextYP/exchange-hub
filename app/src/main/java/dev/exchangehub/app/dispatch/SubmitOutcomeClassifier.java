package dev.exchangehub.app.dispatch;

/**
 * Classification of the answer to {@code POST /operations} (spec §7.1, first table; ADR-0004). The decisive question is
 * whether the request could have been processed: if so, the outcome is unknown and the next step is a status request,
 * never a blind re-send (D03).
 */
final class SubmitOutcomeClassifier {

    enum Class {
        /** 202: accepted for the first time (T2). */
        ACCEPTED,
        /** 200 with {@code duplicate: true}: the key is known, not executed again (T2). */
        DUPLICATE_ACCEPTED,
        /** The request was not processed (no connection, 503, 429): the same submit is repeated after a pause (T3). */
        TRANSIENT,
        /** Timeout, reset, 500, 502, 504, 408: may have been processed (T4). */
        OUTCOME_UNKNOWN,
        /** Rejected by content (422, 400, 409 and other 4xx): never retried (T7). */
        PERMANENT,
        /** 401/403: our own credentials are wrong. Not the task's fault, so no T7: retried with an attention flag. */
        CONFIGURATION_ERROR
    }

    private SubmitOutcomeClassifier() { }

    static Class classify(CallResult r) {
        return switch (r) {
            case CallResult.NotSent n -> Class.TRANSIENT;
            case CallResult.NoAnswer n -> Class.OUTCOME_UNKNOWN;
            case CallResult.Response h -> byStatus(h);
        };
    }

    private static Class byStatus(CallResult.Response h) {
        int s = h.status();
        if (s == 202) {
            return Class.ACCEPTED;
        }
        if (s == 200) {
            // only an explicit duplicate counts: a proxy's 200 with an error page must not make the task ACCEPTED
            boolean duplicate = h.body() != null && h.body().path("duplicate").asBoolean(false);
            return duplicate ? Class.DUPLICATE_ACCEPTED : Class.OUTCOME_UNKNOWN;
        }
        if (s == 503 || s == 429) {
            return Class.TRANSIENT;
        }
        if (s == 401 || s == 403) {
            return Class.CONFIGURATION_ERROR;
        }
        if (s == 408) {
            return Class.OUTCOME_UNKNOWN;
        }
        if (s >= 400 && s < 500) {
            return Class.PERMANENT;
        }
        return Class.OUTCOME_UNKNOWN; // 500, 502, 504 and everything we do not understand: ask before sending again
    }
}
