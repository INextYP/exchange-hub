package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.dispatch.CallResult.NoAnswer;
import dev.exchangehub.app.dispatch.CallResult.NotSent;
import dev.exchangehub.app.dispatch.CallResult.Response;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Spec §7.1: every status class for submit and for status check. */
class OutcomeClassifiersTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Response http(int status) {
        return new Response(status, null, null);
    }

    private static Response http(int status, String json) {
        return new Response(status, null, JSON.readTree(json));
    }

    // ---- submit ------------------------------------------------------------------------------------------

    @Test
    void submit_acceptedFirstTimeAndDuplicate() {
        assertThat(SubmitOutcomeClassifier.classify(http(202, "{\"duplicate\":false}"))).isEqualTo(SubmitOutcomeClassifier.Class.ACCEPTED);
        assertThat(SubmitOutcomeClassifier.classify(http(200, "{\"duplicate\":true}"))).isEqualTo(SubmitOutcomeClassifier.Class.DUPLICATE_ACCEPTED);
    }

    @Test
    void submit_requestThatCertainlyWasNotProcessedIsTransient() {
        assertThat(SubmitOutcomeClassifier.classify(new NotSent("connection refused"))).isEqualTo(SubmitOutcomeClassifier.Class.TRANSIENT);
        assertThat(SubmitOutcomeClassifier.classify(http(503))).isEqualTo(SubmitOutcomeClassifier.Class.TRANSIENT);
        assertThat(SubmitOutcomeClassifier.classify(new Response(429, 5, null))).isEqualTo(SubmitOutcomeClassifier.Class.TRANSIENT);
    }

    @Test
    void submit_requestThatMayHaveBeenProcessedIsAnUnknownOutcome() {
        assertThat(SubmitOutcomeClassifier.classify(new NoAnswer("read timeout"))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
        for (int status : new int[] {500, 502, 504, 408}) {
            assertThat(SubmitOutcomeClassifier.classify(http(status))).as("status %d", status).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
        }
    }

    @Test
    void submit_contentRejectionsAreNeverRetried() {
        for (int status : new int[] {400, 404, 409, 410, 418, 422}) {
            assertThat(SubmitOutcomeClassifier.classify(http(status))).as("status %d", status).isEqualTo(SubmitOutcomeClassifier.Class.PERMANENT);
        }
    }

    @Test
    void submit_ourOwnCredentialsBeingWrongIsNotTheTasksFault() {
        assertThat(SubmitOutcomeClassifier.classify(http(401))).isEqualTo(SubmitOutcomeClassifier.Class.CONFIGURATION_ERROR);
        assertThat(SubmitOutcomeClassifier.classify(http(403))).isEqualTo(SubmitOutcomeClassifier.Class.CONFIGURATION_ERROR);
    }

    @Test
    void submit_anAnswerWeDoNotUnderstandIsTreatedAsUnknownNeverAsBlindRetry() {
        assertThat(SubmitOutcomeClassifier.classify(http(201))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
        assertThat(SubmitOutcomeClassifier.classify(http(302))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
        assertThat(SubmitOutcomeClassifier.classify(http(507))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
    }

    @Test
    void submit_a200IsAcceptedOnlyWhenItSaysDuplicate() {
        // a proxy or load balancer answering 200 with an HTML error page must not move the task to ACCEPTED
        assertThat(SubmitOutcomeClassifier.classify(new Response(200, null, null))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
        assertThat(SubmitOutcomeClassifier.classify(http(200, "{\"duplicate\":false}"))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
        assertThat(SubmitOutcomeClassifier.classify(http(200, "{\"status\":\"ok\"}"))).isEqualTo(SubmitOutcomeClassifier.Class.OUTCOME_UNKNOWN);
    }

    // ---- status check ------------------------------------------------------------------------------------

    @Test
    void status_resultFoundOnlyForAResultMessage() {
        assertThat(StatusOutcomeClassifier.classify(http(200, "{\"status\":\"COMPLETED\",\"latestResult\":{\"kind\":\"RESULT\",\"outcome\":\"SUCCEEDED\"}}")))
                .isEqualTo(StatusOutcomeClassifier.Class.RESULT);
        assertThat(StatusOutcomeClassifier.classify(http(200, "{\"status\":\"RECEIVED\",\"latestResult\":null}")))
                .isEqualTo(StatusOutcomeClassifier.Class.FOUND);
        assertThat(StatusOutcomeClassifier.classify(http(200, "{\"status\":\"RECEIVED\",\"latestResult\":{\"kind\":\"PROGRESS\"}}")))
                .isEqualTo(StatusOutcomeClassifier.Class.FOUND);
        assertThat(StatusOutcomeClassifier.classify(http(200, "{\"status\":\"RECEIVED\"}"))).isEqualTo(StatusOutcomeClassifier.Class.FOUND);
    }

    @Test
    void status_notFoundIsNotAnError() {
        assertThat(StatusOutcomeClassifier.classify(http(404))).isEqualTo(StatusOutcomeClassifier.Class.NOT_FOUND);
    }

    @Test
    void status_noAnswerIsTransient() {
        assertThat(StatusOutcomeClassifier.classify(new NotSent("refused"))).isEqualTo(StatusOutcomeClassifier.Class.TRANSIENT);
        assertThat(StatusOutcomeClassifier.classify(new NoAnswer("timeout"))).isEqualTo(StatusOutcomeClassifier.Class.TRANSIENT);
        for (int status : new int[] {500, 502, 503, 504, 429, 408}) {
            assertThat(StatusOutcomeClassifier.classify(http(status))).as("status %d", status).isEqualTo(StatusOutcomeClassifier.Class.TRANSIENT);
        }
    }

    @Test
    void status_ourTokenBeingRejectedIsAConfigurationErrorNotAPerTaskIntegrationError() {
        assertThat(StatusOutcomeClassifier.classify(http(401))).isEqualTo(StatusOutcomeClassifier.Class.CONFIGURATION_ERROR);
        assertThat(StatusOutcomeClassifier.classify(http(403))).isEqualTo(StatusOutcomeClassifier.Class.CONFIGURATION_ERROR);
    }

    @Test
    void status_otherClientErrorsAreIntegrationErrors() {
        for (int status : new int[] {400, 405, 422}) {
            assertThat(StatusOutcomeClassifier.classify(http(status))).as("status %d", status).isEqualTo(StatusOutcomeClassifier.Class.REQUEST_ERROR);
        }
    }
}
