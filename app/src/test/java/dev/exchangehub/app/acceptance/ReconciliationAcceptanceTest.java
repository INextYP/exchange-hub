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

    private Api.Res actWith(JsonNode item, String action, String comment) {
        return Api.as("operator1").post("/api/reconciliation/items/" + item.get("id").asString() + "/actions",
                Map.of("action", action, "expectedVersion", item.get("taskVersion").asLong(), "comment", comment));
    }

    @Test
    void sD07_8_acknowledgeOnAFinalTaskRaisesTheFlagAndThenResolvesItWithTheComment() {
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.forget(id).status()).isEqualTo(204);

        JsonNode item = item(runReconciliation(), id);
        assertThat(item.get("type").asString()).isEqualTo("MISSING_EXTERNALLY");
        assertThat(list(item.get("suggestedActions"))).extracting(JsonNode::asString).containsExactly("ACKNOWLEDGE");
        assertThat(actWith(item, "ACKNOWLEDGE", "Принято к сведению оператором").status()).isEqualTo(200);

        List<JsonNode> history = list(details(id).at("/audit"));
        int flagged = indexOf(history, "reconciliation");
        int resolved = indexOf(history, "Принято к сведению оператором");
        assertThat(flagged).as("flag raised with the reason reconciliation: %s", history).isGreaterThanOrEqualTo(0);
        assertThat(resolved).as("T19 with the operator comment: %s", history).isGreaterThan(flagged);
        assertThat(history.get(flagged).get("actor").asString()).isEqualTo("operator1");
        assertThat(details(id).at("/task/discrepancy").asBoolean()).as("T19 cleared the flag").isFalse();

        // the same evidence is not offered again
        assertThat(list(runReconciliation().get("items"))).noneMatch(i -> i.get("taskId").asString().equals(id.toString()));
    }

    private static int indexOf(List<JsonNode> history, String reason) {
        for (int i = 0; i < history.size(); i++) {
            if (reason.equals(history.get(i).path("reason").asString(null))) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void sD07_9_acknowledgeWhereTheTableDoesNotOfferItIsRefusedAndChangesNothing() {
        setFaults("dropResultNext", 1);
        UUID id = createTask("CONTRACT-001");
        pump();
        JsonNode item = item(runReconciliation(), id);
        assertThat(item.get("type").asString()).isEqualTo("RESULT_NOT_RECEIVED");
        long version = details(id).at("/task/version").asLong();

        for (String action : List.of("ACKNOWLEDGE", "OPEN_DISCREPANCY_RESOLUTION", "RETRY_SEND")) {
            Api.Res r = actWith(item, action, "Не предлагается для этой строки");
            assertThat(r.status()).as("%s: %s", action, r).isEqualTo(409);
            assertThat(r.at("/code").asString()).isEqualTo("INVALID_TRANSITION");
        }
        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("ACCEPTED");
        assertThat(d.at("/task/version").asLong()).as("nothing happened").isEqualTo(version);
    }

    @Test
    void sD07_10_openDiscrepancyResolutionClosesTheRowButLeavesTheDiscrepancyForTheTaskCard() {
        setFaults("dropResultNext", 1);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(Api.as("operator1").post("/api/operator/tasks/" + id + "/close",
                Map.of("expectedVersion", details(id).at("/task/version").asLong(), "reason", "Закрыто, результата нет")).status()).isEqualTo(200);
        JsonNode applyRow = item(runReconciliation(), id);
        assertThat(applyRow.get("type").asString()).isEqualTo("CLOSED_BUT_EXECUTED");
        assertThat(actWith(applyRow, "APPLY_EXTERNAL_STATE", "Результат есть у эмулятора").status()).isEqualTo(200);
        assertThat(details(id).at("/task/discrepancy").asBoolean()).isTrue();

        JsonNode openRow = item(runReconciliation(), id);
        assertThat(list(openRow.get("suggestedActions"))).extracting(JsonNode::asString).containsExactly("OPEN_DISCREPANCY_RESOLUTION");
        Api.Res r = actWith(openRow, "OPEN_DISCREPANCY_RESOLUTION", "Разбор в карточке");
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(r.at("/resolvedAction").asString()).isEqualTo("OPEN_DISCREPANCY_RESOLUTION");

        JsonNode d = details(id);
        assertThat(d.at("/task/discrepancy").asBoolean()).as("still to be resolved in the card (T14/T15)").isTrue();
        assertThat(list(d.at("/audit"))).anySatisfy(e -> {
            assertThat(e.get("action").asString()).isEqualTo("RECONCILIATION_ACTION");
            assertThat(e.at("/details/note").asString("")).contains("task card");
        });
    }
}
