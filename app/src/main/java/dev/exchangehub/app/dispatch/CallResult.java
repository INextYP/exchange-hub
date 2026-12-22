package dev.exchangehub.app.dispatch;

import tools.jackson.databind.JsonNode;

/**
 * What came back from one HTTP call to the external system, reduced to what the classifiers need (spec §7.1).
 * The three cases differ in what we know about the request: an {@link Response} was answered, a {@link NotSent} certainly
 * did not reach the handler, a {@link NoAnswer} may have been processed.
 */
sealed interface CallResult {

    /** An HTTP answer. {@code retryAfterSeconds} is null when the header is absent or not a number of seconds. */
    record Response(int status, Integer retryAfterSeconds, JsonNode body) implements CallResult {
        String problemCode() {
            return body != null && body.hasNonNull("code") ? body.get("code").asString() : null;
        }

        String problemDetail() {
            return body != null && body.hasNonNull("detail") ? body.get("detail").asString() : null;
        }
    }

    /** Connection refused, DNS failure or connect timeout: the request was not processed. */
    record NotSent(String error) implements CallResult { }

    /** Read timeout, connection reset after the request went out: the request may or may not have been processed. */
    record NoAnswer(String error) implements CallResult { }
}
