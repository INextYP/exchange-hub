package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D05: transient errors retried without limit with growing pauses; permanent errors not retried. S-D05-1..3, 8, 9. */
class RetryAcceptanceTest extends AcceptanceTest {

    @Test
    void sD05_1_unavailableIsRetriedWithGrowingPausesUntilCompleted() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();                          // attempt 1
        advance(Duration.ofSeconds(1));  // attempt 2 (base 2s * 0.5 jitter)
        advance(Duration.ofSeconds(2));  // attempt 3

        JsonNode d = details(id);
        List<JsonNode> attempts = list(d.at("/attempts"));
        assertThat(attempts).hasSize(3);
        assertThat(attempts).allSatisfy(a -> assertThat(a.get("outcome").asString()).isEqualTo("TRANSIENT_ERROR"));
        assertThat(pause(attempts.get(1))).isGreaterThan(pause(attempts.get(0)));
        assertThat(pause(attempts.get(2))).isGreaterThan(pause(attempts.get(1)));
        assertThat(d.at("/task/state").asString()).isEqualTo("PENDING_DISPATCH");
        assertThat(initiatorView(id).at("/userStatus/label").asString()).isEqualTo("Отправляется");

        setFaults("unavailable", false);
        advance(Duration.ofSeconds(4));

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD05_2_attentionAfterThresholdButRetriesNeverStop() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();
        for (int i = 0; i < 4; i++) {
            advance(Duration.ofMinutes(5)); // 20 min > attentionAfter (15 min)
        }

        JsonNode d = details(id);
        assertThat(d.at("/task/attentionRequired").asBoolean()).isTrue();
        assertThat(list(Api.as("operator1").get("/api/operator/queue?problem=ATTENTION_REQUIRED").at("/items")))
                .extracting(i -> i.at("/task/id").asString()).contains(id.toString());
        JsonNode view = initiatorView(id);
        assertThat(view.at("/userStatus/label").asString()).isEqualTo("Отправляется");
        assertThat(view.at("/userStatus/delayNotice").asString()).isNotBlank();
        assertThat(view.at("/userStatus/actionRequired").asBoolean()).isFalse();

        for (int i = 0; i < 30; i++) {
            advance(Duration.ofMinutes(5));
        }
        JsonNode later = details(id);
        assertThat(list(later.at("/attempts")).size()).as("no attempt limit").isGreaterThan(30);
        assertThat(later.at("/nextAttemptAt").isNull()).as("a next attempt is still scheduled").isFalse();
        assertThat(later.at("/task/state").asString()).isEqualTo("PENDING_DISPATCH");
    }

    @Test
    void sD05_3_contentRejectionIsPermanentAndNotRetried() {
        UUID id = createTask("REJECT-1");
        pump();
        advance(Duration.ofHours(1));

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("REJECTED");
        List<JsonNode> attempts = list(d.at("/attempts"));
        assertThat(attempts).hasSize(1);
        assertThat(attempts.getFirst().get("outcome").asString()).isEqualTo("PERMANENT_ERROR");
        assertThat(attempts.getFirst().get("httpStatus").asInt()).isEqualTo(422);
        assertThat(emulator.executions(id).status()).as("rejected content is not stored by the emulator").isEqualTo(200);
        assertThat(emulator.submissions(id)).isZero();
        assertThat(list(Api.as("operator1").get("/api/operator/queue?problem=REJECTED").at("/items")))
                .extracting(i -> i.at("/task/id").asString()).contains(id.toString());
        assertThat(initiatorView(id).at("/userStatus/code").asString()).isEqualTo("ACTION_REQUIRED");
    }

    @Test
    void sD05_8_lostResultDeliveryIsRecoveredByPollingStatus() {
        setFaults("dropResultNext", 1);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).as("result was produced but not delivered").isEqualTo("ACCEPTED");

        advance(Duration.ofMinutes(10)); // resultTimeout

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("COMPLETED");
        assertThat(list(d.at("/attempts"))).anySatisfy(a -> {
            assertThat(a.get("kind").asString()).isEqualTo("STATUS_CHECK");
            assertThat(a.get("outcome").asString()).isEqualTo("RESULT_FOUND");
        });
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD05_9_unknownOutcomeIsNeverResentBlindly() {
        // Only the app dispatcher runs until the end: the emulator neither executes queued work nor pushes results,
        // so the task can learn the outcome only by asking (review PR1 #1).
        setFaults("loseResponseNext", 1);
        UUID id = createTask("CONTRACT-001");
        system.dispatchOnly();                       // submit executed by the emulator, response lost → OUTCOME_UNKNOWN
        setFaults("unavailable", true);              // status checks now fail with 503
        for (int i = 0; i < 3; i++) {
            system.clock.advance(Duration.ofSeconds(3)); // ≥ first pauses (base 2 s)
            system.dispatchOnly();
        }

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("OUTCOME_UNKNOWN");
        List<JsonNode> attempts = list(d.at("/attempts"));
        assertThat(attempts.subList(1, attempts.size()))
                .as("after the unknown outcome only status checks, no re-submit")
                .allSatisfy(a -> assertThat(a.get("kind").asString()).isEqualTo("STATUS_CHECK"));

        setFaults("unavailable", false);
        system.clock.advance(Duration.ofSeconds(30));
        system.dispatchOnly();                       // status check finds the result (latestResult) → COMPLETED by pull
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.submissions(id)).isEqualTo(1);
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD05_11_rateLimitIsTransientAndRespectsRetryAfter() {
        setFaults("rateLimitNext", 1);
        UUID id = createTask("CONTRACT-001");
        pump();

        JsonNode first = list(details(id).at("/attempts")).getFirst();
        assertThat(first.get("httpStatus").asInt()).isEqualTo(429);
        assertThat(first.get("outcome").asString()).isEqualTo("TRANSIENT_ERROR");
        assertThat(pause(first)).as("pause ≥ Retry-After (emulator sends 5 s)").isGreaterThanOrEqualTo(5_000);

        advance(Duration.ofSeconds(4));
        assertThat(list(details(id).at("/attempts"))).as("no attempt before Retry-After").hasSize(1);
        advance(Duration.ofSeconds(2));
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    private static long pause(JsonNode attempt) {
        return Duration.between(Instant.parse(attempt.get("finishedAt").asString()),
                Instant.parse(attempt.get("nextAttemptAt").asString())).toMillis();
    }
}
