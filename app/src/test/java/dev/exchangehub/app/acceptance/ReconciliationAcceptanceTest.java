package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D07: reconciliation compares both systems and acts through the state machine. S-D07-4..6. */
class ReconciliationAcceptanceTest extends AcceptanceTest {

    private JsonNode runReconciliation() {
        Api.Res r = Api.as("operator1").post("/api/reconciliation/runs", null);
        assertThat(r.status()).as("%s", r).isEqualTo(201);
        return r.json();
    }

    private static JsonNode item(JsonNode run, UUID taskId) {
        return list(run.get("items")).stream()
                .filter(i -> i.get("taskId").asString().equals(taskId.toString()))
                .findFirst().orElseThrow(() -> new AssertionError("no reconciliation item for " + taskId + " in " + run));
    }

    private Api.Res act(JsonNode item, String action) {
        return Api.as("operator1").post("/api/reconciliation/items/" + item.get("id").asString() + "/actions",
                Map.of("action", action, "expectedVersion", item.get("taskVersion").asLong(), "comment", "Сверка"));
    }

    @Test
    void sD07_4_forgottenOperationIsFoundAndResent() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(emulator.forget(id).status()).isEqualTo(204);

        JsonNode item = item(runReconciliation(), id);
        assertThat(item.get("type").asString()).isEqualTo("MISSING_EXTERNALLY");
        assertThat(list(item.get("suggestedActions"))).extracting(JsonNode::asString).contains("RETRY_SEND");

        assertThat(act(item, "RETRY_SEND").status()).isEqualTo(200);
        setFaults("executionDelayMs", 0);
        pump();

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD07_5_resultNotReceivedIsAppliedFromExternalState() {
        setFaults("dropResultNext", 1);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");

        JsonNode item = item(runReconciliation(), id);
        assertThat(item.get("type").asString()).isEqualTo("RESULT_NOT_RECEIVED");
        assertThat(item.get("externalState").asString()).isEqualTo("COMPLETED");

        Api.Res r = act(item, "APPLY_EXTERNAL_STATE");
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(state(id)).isEqualTo("COMPLETED");
    }

    @Test
    void sD07_6_staleReconciliationRowIsRejected() {
        setFaults("dropResultNext", 1);
        UUID id = createTask("CONTRACT-001");
        pump();
        JsonNode item = item(runReconciliation(), id);
        long version = details(id).at("/task/version").asLong();
        assertThat(Api.as("operator1").post("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", version)).status())
                .isEqualTo(202); // task changes after the row was produced

        Api.Res r = act(item, "APPLY_EXTERNAL_STATE");

        assertThat(r.status()).as("%s", r).isEqualTo(409);
        assertThat(r.at("/code").asString()).isEqualTo("RECONCILIATION_STALE");
    }

    @Test
    void sD07_7_matchingTasksProduceNoItemsAndSupervisorCanOnlyRead() {
        UUID id = createTask("CONTRACT-001");
        pump();

        JsonNode run = runReconciliation();
        assertThat(list(run.get("items"))).noneMatch(i -> i.get("taskId").asString().equals(id.toString()));
        assertThat(run.get("checked").asInt()).isGreaterThanOrEqualTo(1);

        Api supervisor = Api.as("supervisor1");
        assertThat(supervisor.get("/api/reconciliation/runs/latest").status()).isEqualTo(200);
        assertThat(supervisor.post("/api/reconciliation/runs", null).status()).isEqualTo(403);
    }
}
