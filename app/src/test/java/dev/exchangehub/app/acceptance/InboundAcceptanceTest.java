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
        assertThat(operator.get("/api/operator/queue").at("/quarantineOpen").asLong()).isZero();
    }

    @Test
    void sD05_5_invalidSignatureIsQuarantinedAndDoesNotBlockTheRealMessage() {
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
        assertThat(list(Api.as("operator1").get("/api/operator/quarantine").at("/items")))
                .anySatisfy(i -> assertThat(i.get("reason").asString()).isEqualTo("INVALID_SIGNATURE"));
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
}
