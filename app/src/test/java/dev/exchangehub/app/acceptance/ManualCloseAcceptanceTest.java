package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D06: "close manually" instead of "consider completed"; late result → discrepancy → resolution. S-D06-*. */
class ManualCloseAcceptanceTest extends AcceptanceTest {

    private static final String REPORT = "/api/reports/completion?from=2026-12-21T00:00:00Z&to=2026-12-22T00:00:00Z";

    private Api.Res close(UUID id, String reason) {
        long version = details(id).at("/task/version").asLong();
        return Api.as("operator1").post("/api/operator/tasks/" + id + "/close",
                reason == null ? Map.of("expectedVersion", version) : Map.of("expectedVersion", version, "reason", reason));
    }

    private Api.Res resolve(UUID id, String resolution) {
        long version = details(id).at("/task/version").asLong();
        return Api.as("operator1").post("/api/operator/tasks/" + id + "/resolve-discrepancy",
                Map.of("expectedVersion", version, "resolution", resolution, "comment", "Разбор после восстановления связи"));
    }

    @Test
    void sD06_1_closeRequiresReasonIsNotGreenNotInReportAndStopsResending() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();

        Api.Res noReason = close(id, null);
        Api.Res closed = close(id, "Внешняя система недоступна, согласовано с инициатором");

        assertThat(noReason.status()).as("%s", noReason).isEqualTo(422);
        assertThat(closed.status()).as("%s", closed).isEqualTo(200);
        JsonNode view = initiatorView(id);
        assertThat(view.at("/state").asString()).isEqualTo("CLOSED_MANUALLY");
        assertThat(view.at("/userStatus/code").asString()).isEqualTo("CLOSED_UNCONFIRMED");
        assertThat(view.at("/userStatus/label").asString()).isEqualTo("Закрыто оператором, не подтверждено");
        assertThat(view.at("/userStatus/tone").asString()).isEqualTo("warning");
        assertThat(Api.as("supervisor1").get(REPORT).at("/completedTotal").asInt()).isZero();
        assertThat(Api.as("supervisor1").get(REPORT).at("/closedManuallyUnconfirmed").asInt()).isEqualTo(1);

        setFaults("unavailable", false);
        advance(Duration.ofHours(1));
        assertThat(emulator.submissions(id)).as("no re-send after manual close").isZero();
    }

    @Test
    void sD06_2_lateSuccessAfterCloseCreatesDiscrepancyThatMustBeAccepted() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");
        assertThat(close(id, "Долго нет результата, снимаем с очереди").status()).isEqualTo(200);

        advance(Duration.ofMinutes(10));

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("CLOSED_MANUALLY");
        assertThat(d.at("/task/discrepancy").asBoolean()).isTrue();
        assertThat(d.at("/externalVerdict").asString()).isEqualTo("RESULT_RECEIVED");
        assertThat(d.at("/externalResult/outcome").asString()).isEqualTo("SUCCEEDED");
        assertThat(Api.as("supervisor1").get(REPORT).at("/closedManuallyAwaitingResolution").asInt()).isEqualTo(1);

        Api.Res keep = resolve(id, "KEEP_CLOSED");
        assertThat(keep.status()).as("%s", keep).isEqualTo(422);
        assertThat(keep.at("/code").asString()).isEqualTo("KEEP_CLOSED_NOT_ALLOWED");

        Api.Res accept = resolve(id, "ACCEPT_EXTERNAL_RESULT");
        assertThat(accept.status()).as("%s", accept).isEqualTo(200);
        assertThat(state(id)).isEqualTo("COMPLETED");
        Api.Res report = Api.as("supervisor1").get(REPORT);
        assertThat(report.at("/completedTotal").asInt()).isEqualTo(1);
        assertThat(report.at("/items/0/confirmedAfterManualClose").asBoolean()).isTrue();
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD06_3_afterCloseStatusIsStillCheckedAndNotFoundConfirmsTheClose() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(close(id, "Внешняя система недоступна").status()).isEqualTo(200);

        setFaults("unavailable", false);
        advance(Duration.ofMinutes(10));

        JsonNode d = details(id);
        assertThat(d.at("/externalVerdict").asString()).isEqualTo("NOT_FOUND");
        assertThat(emulator.executionCount(id)).isZero();
        int attemptsAfterVerdict = d.at("/attempts").size();
        advance(Duration.ofHours(1));
        assertThat(details(id).at("/attempts").size()).as("status checks stop after a definite answer").isEqualTo(attemptsAfterVerdict);
    }

    @Test
    void sD06_4_lateFailureAfterCloseMayStayClosed() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask(Api.as("initiator1"), taskInput("ISSUE_CERTIFICATE", "CONTRACT-001", "2000000", null));
        pump();
        assertThat(close(id, "Снимаем с очереди").status()).isEqualTo(200);
        advance(Duration.ofMinutes(10));
        assertThat(details(id).at("/externalResult/outcome").asString()).isEqualTo("FAILED");

        Api.Res keep = resolve(id, "KEEP_CLOSED");

        assertThat(keep.status()).as("%s", keep).isEqualTo(200);
        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("CLOSED_MANUALLY");
        assertThat(d.at("/task/discrepancy").asBoolean()).isFalse();
    }
}
