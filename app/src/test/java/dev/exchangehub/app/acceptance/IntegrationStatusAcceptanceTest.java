package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** H11: a rejected client token is one shared alarm, not one per task; tasks keep retrying and leave when the token is fixed. */
class IntegrationStatusAcceptanceTest extends AcceptanceTest {

    private static final String TOKEN_KEY = "exchange-hub.emulator.client-token";

    @Test
    void sIntegration1_rejectedTokenIsOneSharedAlarmTasksKeepRetryingAndLeaveWhenFixed() {
        List<UUID> ids = new ArrayList<>();
        try {
            system.restartApp(Map.of(TOKEN_KEY, "wrong-token"));
            for (int i = 0; i < 3; i++) {
                ids.add(createTask("CONTRACT-40" + i));
            }
            pump();
            for (int i = 0; i < 5; i++) {
                advance(Duration.ofMinutes(5)); // 25 min: past the 15 min attention threshold
            }

            for (UUID id : ids) {
                assertThat(system.appCount("select count(*) from dispatch_attempt where task_id = ? and http_status = 401", id))
                        .as("attempts of %s are refused with 401 and keep coming", id).isGreaterThan(3);
                assertThat(system.appCount("select count(*) from dispatch_attempt where task_id = ? and http_status is distinct from 401", id)).isZero();
                assertThat(state(id)).isEqualTo("PENDING_DISPATCH");
                assertThat(details(id).at("/nextAttemptAt").isNull()).as("still scheduled").isFalse();
            }
            assertThat(system.appCount("select count(*) from tasks where attention_required")).as("no per-task alarm").isZero();
            Api.Res health = Api.anonymous().get("/actuator/health");
            assertThat(health.status()).as("DEGRADED maps to 200, the orchestrator must not restart us: %s", health).isEqualTo(200);
            assertThat(health.at("/components/externalSystem/status").asString()).isEqualTo("DEGRADED");
            JsonNode status = Api.as("operator1").get("/api/operator/integration-status").json();
            assertThat(status.at("/clientTokenRejected").asBoolean()).isTrue();
            assertThat(status.at("/waitingTasks").asInt()).isEqualTo(3);
            assertThat(status.at("/lastHttpStatus").asInt()).isEqualTo(401);
            assertThat(java.time.Instant.parse(status.at("/since").asString())).as("since = the clock time of the first 401")
                    .isEqualTo(dev.exchangehub.app.support.TestSystem.START);
            assertThat(status.at("/lastRejectedAt").isNull()).isFalse();
            assertThat(health.body()).as("no secrets in the anonymous health").doesNotContain("wrong-token");

            system.restartApp(); // the token is fixed
            advance(Duration.ofMinutes(6));
            pump();

            for (UUID id : ids) {
                assertThat(state(id)).as("task %s left on its own", id).isIn("ACCEPTED", "COMPLETED");
                assertThat(emulator.executionCount(id)).as("executed once").isEqualTo(1);
                assertThat(emulator.submissions(id)).isEqualTo(1);
                assertThat(details(id).at("/task/attentionRequired").asBoolean()).isFalse();
                assertThat(details(id).at("/task/userStatus/code").isMissingNode()).as("card carries userStatus (contract)").isFalse();
            }
            Api.Res healthAfter = Api.anonymous().get("/actuator/health");
            assertThat(healthAfter.status()).isEqualTo(200);
            assertThat(healthAfter.at("/components/externalSystem/status").asString()).isEqualTo("UP");
            JsonNode cleared = Api.as("operator1").get("/api/operator/integration-status").json();
            assertThat(cleared.at("/clientTokenRejected").asBoolean()).isFalse();
            assertThat(cleared.at("/waitingTasks").asInt()).isZero();
        } finally {
            if (!system.app().getEnvironment().getProperty(TOKEN_KEY, "").equals(dev.exchangehub.app.support.TestSystem.CLIENT_TOKEN)) {
                system.restartApp(); // never leave the shared app with the wrong token for the next test
            }
        }
    }
}
