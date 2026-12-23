package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D02: receipt ≠ completion; plain-language statuses; completion report only with an actual result. S-D02-*. */
class UserStatusAcceptanceTest extends AcceptanceTest {

    private static final String REPORT = "/api/reports/completion?from=2026-12-21T00:00:00Z&to=2026-12-22T00:00:00Z";

    @Test
    void sD02_1_acceptedByExternalSystemIsNotShownAsCompleted() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();

        JsonNode view = initiatorView(id);
        assertThat(view.at("/state").asString()).isEqualTo("ACCEPTED");
        assertThat(view.at("/userStatus/code").asString()).isEqualTo("ACCEPTED_BY_EXTERNAL");
        assertThat(view.at("/userStatus/label").asString()).isEqualTo("Принято внешней системой");
        assertThat(view.at("/userStatus/tone").asString()).isEqualTo("info");
        assertThat(view.at("/userStatus/actionRequired").asBoolean()).isFalse();
        // H21: next to the badge the initiator reads that receipt is not completion
        assertThat(view.at("/userStatus/label").asString()).isNotEqualTo("Выполнено");
        assertThat(view.at("/userStatus/hint").asString())
                .isEqualTo("Внешняя система получила задание, ждём результат. «Выполнено» появится, когда придёт результат.");

        Api.Res report = Api.as("supervisor1").get(REPORT);
        assertThat(report.status()).as("%s", report).isEqualTo(200);
        assertThat(report.at("/completedTotal").asInt()).isZero();
    }

    @Test
    void sD02_2_completedOnlyAfterResultAndThenInReport() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        advance(Duration.ofMinutes(10));

        JsonNode view = initiatorView(id);
        assertThat(view.at("/state").asString()).isEqualTo("COMPLETED");
        assertThat(view.at("/userStatus/code").asString()).isEqualTo("COMPLETED");
        assertThat(view.at("/userStatus/label").asString()).isEqualTo("Выполнено");
        assertThat(view.at("/userStatus/tone").asString()).isEqualTo("success");
        assertThat(view.at("/userStatus/hint").isNull()).isTrue();
        assertThat(view.at("/completedAt").isNull()).isFalse();

        Api.Res report = Api.as("supervisor1").get(REPORT);
        assertThat(report.at("/completedTotal").asInt()).isEqualTo(1);
        assertThat(list(report.at("/items"))).extracting(i -> i.get("taskId").asString()).containsExactly(id.toString());
    }

    @Test
    void sD02_3_executionFailureRequiresInitiatorAction() {
        UUID id = createTask(Api.as("initiator1"), taskInput("ISSUE_CERTIFICATE", "CONTRACT-001", "2000000", null));
        pump();

        JsonNode view = initiatorView(id);
        assertThat(view.at("/state").asString()).isEqualTo("REJECTED");
        assertThat(view.at("/userStatus/code").asString()).isEqualTo("ACTION_REQUIRED");
        assertThat(view.at("/userStatus/label").asString()).isEqualTo("Не выполнено — нужно ваше действие");
        assertThat(view.at("/userStatus/actionRequired").asBoolean()).isTrue();
        assertThat(view.at("/resultCode").asString()).isEqualTo("AMOUNT_LIMIT_EXCEEDED");

        Api.Res mine = Api.as("initiator1").get("/api/tasks?actionRequired=true");
        assertThat(list(mine.at("/items"))).extracting(t -> t.get("id").asString()).containsExactly(id.toString());
        assertThat(Api.as("supervisor1").get(REPORT).at("/completedTotal").asInt()).isZero();
    }

    @Test
    void sD02_4_initiatorAcknowledgesRejection() {
        UUID id = createTask(Api.as("initiator1"), taskInput("ISSUE_CERTIFICATE", "CONTRACT-001", "2000000", null));
        pump();
        Api initiator = Api.as("initiator1");
        long version = initiatorView(id).at("/version").asLong();

        Api.Res ack = initiator.post("/api/tasks/" + id + "/acknowledge", Map.of("expectedVersion", version));

        assertThat(ack.status()).as("%s", ack).isEqualTo(200);
        assertThat(ack.at("/userStatus/actionRequired").asBoolean()).isFalse();
        assertThat(list(initiator.get("/api/tasks?actionRequired=true").at("/items"))).isEmpty();
    }

    @Test
    void sD02_5_operatorMarksRejectionReviewedAndItLeavesTheQueue() {
        UUID id = createTask(Api.as("initiator1"), taskInput("ISSUE_CERTIFICATE", "CONTRACT-001", "2000000", null));
        pump();
        Api operator = Api.as("operator1");
        assertThat(list(operator.get("/api/operator/queue").at("/items")))
                .extracting(i -> i.at("/task/id").asString()).contains(id.toString());
        long version = details(id).at("/task/version").asLong();

        Api.Res noComment = operator.post("/api/operator/tasks/" + id + "/acknowledge-rejection", Map.of("expectedVersion", version));
        Api.Res ok = operator.post("/api/operator/tasks/" + id + "/acknowledge-rejection",
                Map.of("expectedVersion", version, "comment", "Сумма превышает лимит, инициатор уведомлён"));

        assertThat(noComment.status()).as("%s", noComment).isEqualTo(422);
        assertThat(ok.status()).as("%s", ok).isEqualTo(200);
        assertThat(list(operator.get("/api/operator/queue").at("/items")))
                .extracting(i -> i.at("/task/id").asString()).doesNotContain(id.toString());
    }
}
