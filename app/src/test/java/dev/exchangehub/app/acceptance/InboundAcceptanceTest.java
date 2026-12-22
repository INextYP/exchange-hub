package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D05 inbound side: quarantine, signature, raw-first storage that never loses a result (B1). S-D05-4..7. */
class InboundAcceptanceTest extends AcceptanceTest {

    @Test
    void sD05_4_garbageGoesToQuarantineWithRawBodyAndOperatorResolvesIt() {
        assertThat(emulator.injectGarbage().status()).isEqualTo(202);
        pump();

        Api operator = Api.as("operator1");
        Api.Res q = operator.get("/api/operator/quarantine");
        assertThat(q.status()).as("%s", q).isEqualTo(200);
        List<JsonNode> items = list(q.at("/items"));
        assertThat(items).hasSize(1);
        JsonNode item = items.getFirst();
        assertThat(item.get("reason").asString()).isEqualTo("UNPARSEABLE");
        assertThat(item.get("rawBody").asString()).isNotBlank();

        Api.Res resolved = operator.post("/api/operator/quarantine/" + item.get("id").asString() + "/resolve",
                Map.of("comment", "Мусор от эмулятора, демонстрация"));
        assertThat(resolved.status()).as("%s", resolved).isEqualTo(200);
        assertThat(list(operator.get("/api/operator/quarantine").at("/items"))).isEmpty();
        Api.Res queue = operator.get("/api/operator/queue");
        assertThat(queue.status()).as("the operator queue exists (PR6): %s", queue).isEqualTo(200);
        assertThat(queue.at("/quarantineOpen").asLong()).isZero();
    }

    @Test
    void sD05_5_invalidSignatureIsRejectedUnstoredAndDoesNotBlockTheRealMessage() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");
        UUID messageId = UUID.randomUUID();
        String body = resultMessage(messageId, id, 2, "RESULT", "SUCCEEDED");

        Api.Res forged = postInbound(body, false);
        Api.Res genuine = postInbound(body, true);

        assertThat(forged.status()).as("%s", forged).isEqualTo(401);
        assertThat(forged.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(system.appCount("select count(*) from inbound_message where raw_body = convert_to(?, 'UTF8') and status <> 'PROCESSED'", body))
                .as("a forged request is not stored (H14)").isZero();
        assertThat(rejections().at("/total").asLong()).as("counted instead (H14)").isEqualTo(1);
        assertThat(genuine.status()).as("%s", genuine).isEqualTo(200);
        assertThat(genuine.at("/status").asString()).isEqualTo("APPLIED");
        assertThat(state(id)).isEqualTo("COMPLETED");
    }

    @Test
    void sD05_6_crashBetweenRawSaveAndApplyIsRecoveredByRedelivery() {
        system.inboundFaults.crashAfterRawSave(2); // PROGRESS and RESULT first deliveries fail after raw save
        UUID id = createTask("CONTRACT-001");
        pump();
        // emulator redelivery pause is 1 s, 2 s, … (spec §6.2); 5 s stays well below the reprocessor threshold
        // (60 s), so recovery must come from redelivery, not from background reprocessing (review PR1 #4)
        advance(Duration.ofSeconds(5));

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(system.appCount("select count(*) from inbound_message"))
                .as("raw records of the crashed deliveries and of the redeliveries are all kept").isGreaterThanOrEqualTo(4);
        assertThat(system.appCount("select count(*) from processed_message"))
                .as("PROGRESS and RESULT each processed exactly once").isEqualTo(2);
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED'"))
                .as("crashed raw records stay RECEIVED and do not occupy the dedup key").isEqualTo(2);
    }

    @Test
    void sD05_7_stuckReceivedMessagesAreReprocessedInBackground() {
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        system.inboundFaults.crashAfterRawSave(1);
        Api.Res r = postInbound(resultMessage(UUID.randomUUID(), id, 2, "RESULT", "SUCCEEDED"), true);
        assertThat(r.status()).as("crash after raw save → 5xx: %s", r).isGreaterThanOrEqualTo(500);
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED'")).isEqualTo(1);

        system.clock.advance(Duration.ofSeconds(61));
        system.app().getBean(dev.exchangehub.app.inbound.InboundReprocessor.class).runOnce();

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED'")).isZero();
    }

    @Test
    void sD05_10_unknownOperationIsQuarantined() {
        Api.Res r = postInbound(resultMessage(UUID.randomUUID(), UUID.randomUUID(), 1, "PROGRESS", null), true);

        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(r.at("/status").asString()).isEqualTo("QUARANTINED");
        assertThat(list(Api.as("operator1").get("/api/operator/quarantine").at("/items")))
                .anySatisfy(i -> assertThat(i.get("reason").asString()).isEqualTo("UNKNOWN_OPERATION"));
    }

    @Test
    void sD05_12_garbageIsAnswered2xxSoItNeverStopsDeliveryOfRealResults() {
        // H07: every stored message, quarantined included, gets 2xx; 4xx only for a bad signature or token
        assertThat(emulator.injectGarbage().status()).isEqualTo(202);
        UUID id = createTask("CONTRACT-001");

        pump();

        assertThat(system.emulatorCount("select count(*) from garbage_messages where state = 'DELIVERED'"))
                .as("the app answered 2xx to the garbage message: the emulator marked it delivered, not rejected").isEqualTo(1);
        assertThat(system.emulatorCount("select count(*) from outbound_messages where state = 'REJECTED'")).isZero();
        assertThat(state(id)).as("the real result after the garbage is delivered and applied").isEqualTo("COMPLETED");
        assertThat(list(Api.as("operator1").get("/api/operator/quarantine").at("/items")))
                .anySatisfy(i -> assertThat(i.get("reason").asString()).isEqualTo("UNPARSEABLE"));
    }

    @Test
    void sD05_13_oversizeSignedMessageIsQuarantinedWith200() {
        String body = "{\"padding\":\"" + "x".repeat(100 * 1024) + "\"}";

        Api.Res r = postInbound(body, true);

        assertThat(r.status()).as("stored in quarantine, so 2xx (H07): %s", r.status()).isEqualTo(200);
        assertThat(r.at("/status").asString()).isEqualTo("QUARANTINED");
        assertThat(list(Api.as("operator1").get("/api/operator/quarantine").at("/items")))
                .anySatisfy(i -> assertThat(i.get("reason").asString()).isEqualTo("PAYLOAD_TOO_LARGE"));
        assertThat(system.appCount("select max(octet_length(raw_body)) from inbound_message")).isEqualTo(64 * 1024);
    }

    /** {@code inboundSignatureRejections} of the operator's integration status (H14). */
    private JsonNode rejections() {
        Api.Res r = Api.as("operator1").get("/api/operator/integration-status");
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        return r.at("/inboundSignatureRejections");
    }

    /** Posts a body signed for an explicit {@code X-Timestamp} (seconds), to test the replay window. */
    private Api.Res postInboundAt(String body, long epochSecond) {
        String ts = Long.toString(epochSecond);
        return Api.anonymous().withoutCsrf().post("/api/inbound/results", body,
                Map.of("X-Timestamp", ts, "X-Signature", sign(ts, body)));
    }

    @Test
    void sSec8_signatureIsCheckedBeforeAnyProcessingAndAForgedResultChangesNothing() {
        // H13.1: a bad signature is answered 401 before parsing; the message never reaches the apply step
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");
        long versionBefore = details(id).at("/task/version").asLong();
        // the emulator already pushed PROGRESS (sequence 1) during pump(): compare before/after, not with zero
        long processedBefore = system.appCount("select count(*) from processed_message");
        long storedBefore = system.appCount("select count(*) from inbound_message");

        Api.Res forgedResult = postInbound(resultMessage(UUID.randomUUID(), id, 2, "RESULT", "SUCCEEDED"), false);
        Api.Res forgedGarbage = postInbound("{ this is not json", false);

        assertThat(forgedResult.status()).as("%s", forgedResult).isEqualTo(401);
        assertThat(forgedResult.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(forgedGarbage.status()).as("signature first: garbage with a bad signature is 401, not a parse result: %s",
                forgedGarbage).isEqualTo(401);
        assertThat(forgedGarbage.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(state(id)).as("a forged result never changes the task").isEqualTo("ACCEPTED");
        assertThat(details(id).at("/task/version").asLong()).isEqualTo(versionBefore);
        assertThat(system.appCount("select count(*) from processed_message")).as("nothing reached the apply step")
                .isEqualTo(processedBefore);
        assertThat(system.appCount("select count(*) from inbound_message"))
                .as("forged requests are not stored (H14), only counted").isEqualTo(storedBefore);
        assertThat(rejections().at("/total").asLong()).isEqualTo(2);
        assertThat(rejections().at("/lastReason").asString()).isEqualTo("signature");
        assertThat(system.appCount("select count(*) from inbound_message where quarantine_reason = 'UNPARSEABLE'"))
                .as("the forged garbage was never parsed").isZero();
    }

    @Test
    void sSec9_aReplayedSignedMessageOutsideTheTimeWindowIsRejected() {
        // H13.6: a correctly signed but old (or future) X-Timestamp is a replay, rejected like a bad signature (±300 s, Clock)
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        long now = now().getEpochSecond();
        String body = resultMessage(UUID.randomUUID(), id, 2, "RESULT", "SUCCEEDED");
        long processedBefore = system.appCount("select count(*) from processed_message"); // PROGRESS already pushed

        long rejectedBefore = rejections().at("/total").asLong();
        Api.Res tooOld = postInboundAt(body, now - 301);
        Api.Res fromTheFuture = postInboundAt(body, now + 301);
        assertThat(rejections().at("/total").asLong()).as("both counted (H14)").isEqualTo(rejectedBefore + 2);
        assertThat(rejections().at("/lastReason").asString()).isEqualTo("window");

        assertThat(tooOld.status()).as("%s", tooOld).isEqualTo(401);
        assertThat(tooOld.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(fromTheFuture.status()).as("%s", fromTheFuture).isEqualTo(401);
        assertThat(state(id)).isEqualTo("ACCEPTED");
        assertThat(system.appCount("select count(*) from processed_message")).isEqualTo(processedBefore);

        Api.Res onTheEdge = postInboundAt(body, now - 300);
        assertThat(onTheEdge.status()).as("inside the window: %s", onTheEdge).isEqualTo(200);
        assertThat(onTheEdge.at("/status").asString()).isEqualTo("APPLIED");
        assertThat(state(id)).isEqualTo("COMPLETED");

        // the same signed message replayed inside the window changes nothing: deduplicated by messageId
        Api.Res replay = postInboundAt(body, now - 10);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.at("/status").asString()).isEqualTo("DUPLICATE");
        assertThat(list(details(id).at("/audit"))).filteredOn(a -> "COMPLETED".equals(a.path("toState").asString())).hasSize(1);
    }

    @Test
    void sSec10_aFreshTimestampWithAnOldSignatureIsRejected() {
        // H14.2: the timestamp is part of the signed data; swapping it for a fresh one breaks the signature
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        long now = now().getEpochSecond();
        String body = resultMessage(UUID.randomUUID(), id, 2, "RESULT", "SUCCEEDED");
        String oldTimestamp = Long.toString(now - 400);
        long processedBefore = system.appCount("select count(*) from processed_message");

        Api.Res r = Api.anonymous().withoutCsrf().post("/api/inbound/results", body,
                Map.of("X-Timestamp", Long.toString(now), "X-Signature", sign(oldTimestamp, body)));

        assertThat(r.status()).as("%s", r).isEqualTo(401);
        assertThat(r.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(state(id)).isEqualTo("ACCEPTED");
        assertThat(system.appCount("select count(*) from processed_message")).as("nothing applied").isEqualTo(processedBefore);
        assertThat(rejections().at("/lastReason").asString()).isEqualTo("signature");
    }

    @Test
    void sSec11_aForgedBodyAbove64KbIsRejectedWith401AndNothingIsStored() {
        // H14: the signature is judged before the size limit, so a forgery is never quarantined as PAYLOAD_TOO_LARGE
        String body = "{\"padding\":\"" + "x".repeat(100 * 1024) + "\"}";

        Api.Res r = postInbound(body, false);

        assertThat(r.status()).as("%s", r.status()).isEqualTo(401);
        assertThat(r.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(system.appCount("select count(*) from inbound_message")).isZero();
        assertThat(rejections().at("/lastReason").asString()).isEqualTo("signature");
    }

    @Test
    void sSec12_missingSignatureOrTimestampHeaderIs401AndCountedAsMissing() {
        String body = resultMessage(UUID.randomUUID(), UUID.randomUUID(), 1, "PROGRESS", null);
        String ts = Long.toString(now().getEpochSecond());

        Api.Res none = Api.anonymous().withoutCsrf().post("/api/inbound/results", body, Map.of());
        assertThat(none.status()).as("%s", none).isEqualTo(401);
        assertThat(none.at("/code").asString()).isEqualTo("INVALID_SIGNATURE");
        assertThat(rejections().at("/lastReason").asString()).isEqualTo("missing");

        Api.Res noSignature = Api.anonymous().withoutCsrf().post("/api/inbound/results", body, Map.of("X-Timestamp", ts));
        Api.Res noTimestamp = Api.anonymous().withoutCsrf().post("/api/inbound/results", body, Map.of("X-Signature", sign(ts, body)));
        assertThat(noSignature.status()).isEqualTo(401);
        assertThat(noTimestamp.status()).isEqualTo(401);
        assertThat(rejections().at("/total").asLong()).isEqualTo(3);
        assertThat(rejections().at("/lastReason").asString()).isEqualTo("missing");
        assertThat(system.appCount("select count(*) from inbound_message")).isZero();
    }

    @Test
    void sD05_14_appDownForTenMinutesThenResultsStillArrive() {
        // H14.3: X-Timestamp is the send time of each attempt; the emulator re-signs every redelivery, so after an outage
        // longer than the 300 s window the redeliveries are inside the window again. No sleep: the MutableClock is advanced.
        setFaults("executionDelayMs", 30_000); // the operation runs during the outage, not before it
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).as("PROGRESS arrived while the app was up").isEqualTo("ACCEPTED");

        system.stopApp();
        try {
            for (int minute = 0; minute < 10; minute++) {
                system.clock.advance(Duration.ofMinutes(1));
                system.emulatorWorkersOnce(); // executes the operation, tries to deliver the RESULT, connection refused
            }
        } finally {
            system.startApp();
        }
        system.clock.advance(Duration.ofSeconds(30)); // the pause of the last failed delivery (cap 30 s) has passed
        assertThat(system.emulatorCount("select count(*) from outbound_messages where kind = 'RESULT' and state = 'PENDING' and attempts > 0"))
                .as("the RESULT was tried while the app was down and is still waiting").isEqualTo(1);

        system.emulatorWorkersOnce(); // redelivery with a fresh timestamp and signature, before the app's own status check
        pump();

        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
        assertThat(system.appCount("select count(*) from processed_message where operation_key = ? and sequence = 2 and source = 'CALLBACK'", id))
                .as("it arrived by push redelivery, not by the status check").isEqualTo(1);
        assertThat(rejections().at("/total").asLong()).as("no redelivery was refused: the fresh timestamp is inside the window").isZero();
    }

    @Test
    void sD06_5_aResultPushedAfterAManualCloseRaisesTheDiscrepancyFlag() {
        // H13.5: the push path, end to end - the real emulator delivers the result over HTTP after the task was closed.
        // The operator close endpoint arrives in PR6, so the close goes through the state machine (the same transition T13).
        // TODO(PR6): close via POST /api/operator/tasks/{id}/close once it exists
        setFaults("executionDelayMs", 60_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");
        system.app().getBean(dev.exchangehub.app.tasks.TaskStateMachine.class).fire(id,
                dev.exchangehub.app.tasks.TaskTransition.CLOSED_BY_OPERATOR,
                dev.exchangehub.app.tasks.TransitionRequest.by("operator1").reason("Долго нет результата, снимаем с очереди"));
        assertThat(state(id)).isEqualTo("CLOSED_MANUALLY");

        advance(Duration.ofMinutes(2)); // the emulator executes and pushes RESULT (sequence 2)

        assertThat(system.appCount("select count(*) from processed_message where operation_key = ? and sequence = 2 and source = 'CALLBACK'", id))
                .as("the result arrived by push, not by a status check").isEqualTo(1);
        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).as("a late result never reopens a closed task (D06)").isEqualTo("CLOSED_MANUALLY");
        assertThat(d.at("/task/discrepancy").asBoolean()).as("discrepancy raised by the pushed result").isTrue();
        assertThat(d.at("/externalResult/outcome").asString()).isEqualTo("SUCCEEDED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sD05_15_applyFailureIsAnswered2xxRetriedThenQuarantined() {
        // H15: stored means 2xx; the reprocessor retries with a growing pause, then quarantines - never an endless retry
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");
        var reprocessor = system.app().getBean(dev.exchangehub.app.inbound.InboundReprocessor.class);

        // a: fails once, the reprocessor applies it - the result is not lost
        system.inboundFaults.failApply(1);
        Api.Res first = postInbound(resultMessage(UUID.randomUUID(), id, 2, "RESULT", "SUCCEEDED"), true);
        assertThat(first.status()).as("stored means 2xx: %s", first).isEqualTo(200);
        assertThat(first.at("/status").asString()).isEqualTo("RECEIVED");
        assertThat(state(id)).isEqualTo("ACCEPTED");
        system.clock.advance(Duration.ofMinutes(1));
        reprocessor.runOnce();
        assertThat(state(id)).as("applied by the reprocessor").isEqualTo("COMPLETED");
        assertThat(system.appCount("select count(*) from processed_message where operation_key = ? and sequence = 2", id)).isEqualTo(1);

        // b: keeps failing - after the attempt limit it goes to the operator quarantine and is not retried again
        UUID other = createTask("CONTRACT-002");
        pump();
        system.inboundFaults.failApply(Integer.MAX_VALUE);
        Api.Res again = postInbound(resultMessage(UUID.randomUUID(), other, 2, "RESULT", "SUCCEEDED"), true);
        assertThat(again.status()).as("%s", again).isEqualTo(200);
        for (int i = 0; i < 10; i++) {
            system.clock.advance(Duration.ofMinutes(11)); // beyond the backoff cap
            reprocessor.runOnce();
        }
        assertThat(system.appCount("select count(*) from inbound_message where status = 'QUARANTINED' and quarantine_reason = 'PROCESSING_FAILED'")).isEqualTo(1);
        assertThat(system.appCount("select max(process_attempts) from inbound_message where quarantine_reason = 'PROCESSING_FAILED'"))
                .as("limit 5, counting the request attempt").isEqualTo(5);
        assertThat(list(Api.as("operator1").get("/api/operator/quarantine").at("/items")))
                .anySatisfy(q -> assertThat(q.get("reason").asString()).isEqualTo("PROCESSING_FAILED"));
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED'")).isZero();
        assertThat(state(other)).isEqualTo("ACCEPTED");
    }
}
