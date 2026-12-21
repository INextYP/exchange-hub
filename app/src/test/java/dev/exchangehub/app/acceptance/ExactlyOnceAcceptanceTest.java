package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * D03 + D04 (identifiers): lost response after execution → status check before retry → exactly one execution.
 * Execution facts come from the emulator itself (D08). S-D03-1, S-D04-1.
 */
class ExactlyOnceAcceptanceTest extends AcceptanceTest {

    @Test
    void sD03_1_lostResponseIsResolvedByStatusCheckAndExecutesOnce() {
        setFaults("loseResponseNext", 1);
        UUID id = createTask("CONTRACT-001");
        // only the app dispatcher: the status check must come before any push could tell the answer (review PR1 #3)
        system.dispatchOnly();                        // submit executed, response lost → OUTCOME_UNKNOWN
        system.clock.advance(Duration.ofSeconds(3));  // ≥ first pause (base 2 s)
        system.dispatchOnly();                        // STATUS_CHECK → latestResult RESULT → COMPLETED by pull

        JsonNode d = details(id);
        List<JsonNode> attempts = list(d.at("/attempts"));
        assertThat(attempts).as("attempts: %s", attempts).hasSizeGreaterThanOrEqualTo(2);
        assertThat(attempts.get(0).get("kind").asString()).isEqualTo("SUBMIT");
        assertThat(attempts.get(0).get("outcome").asString()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(attempts.get(1).get("kind").asString()).as("after an unknown outcome the next call is a status check").isEqualTo("STATUS_CHECK");
        assertThat(d.at("/task/state").asString()).isEqualTo("COMPLETED");

        pump(); // late pushes of PROGRESS/RESULT are ignored, nothing is re-sent
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).as("emulator execution count").isEqualTo(1);
        assertThat(emulator.submissions(id)).as("no blind re-send: emulator received one submission").isEqualTo(1);
    }

    @Test
    void sD04_1_everyAttemptHasItsOwnAttemptIdAndOperationKeyIsStable() {
        setFaults("loseResponseNext", 1);
        UUID id = createTask("CONTRACT-001");
        system.dispatchOnly();
        system.clock.advance(Duration.ofSeconds(3));
        system.dispatchOnly();

        JsonNode d = details(id);
        assertThat(d.at("/operationKey").asString()).isEqualTo(id.toString());
        List<String> appAttemptIds = list(d.at("/attempts")).stream().map(a -> a.get("attemptId").asString()).toList();
        assertThat(appAttemptIds).doesNotHaveDuplicates().hasSizeGreaterThanOrEqualTo(2);

        JsonNode status = emulator.status(id).json();
        List<String> emulatorAttemptIds = list(status.get("attemptIds")).stream().map(JsonNode::asString).toList();
        assertThat(emulatorAttemptIds).containsAll(appAttemptIds);
    }
}
