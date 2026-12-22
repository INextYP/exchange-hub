package dev.exchangehub.app.inbound;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.TestSystem;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.tasks.TaskStateMachine;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Module-level checks of the receiving pipeline (spec 7.5): raw first, size limits, reprocessing. Real database, real beans. */
class InboundReceiverTest {

    private final TestSystem system = TestSystem.get();

    @BeforeEach
    void reset() {
        system.reset();
    }

    private UUID newTask() {
        UUID id = UUID.randomUUID();
        system.app().getBean(TaskStateMachine.class).create(new NewTask(id, UUID.nameUUIDFromBytes("initiator1".getBytes()), "initiator1",
                UUID.randomUUID(), "0".repeat(64), OperationType.ISSUE_CERTIFICATE, "CONTRACT-001", new java.math.BigDecimal("100.00"), null)).orElseThrow();
        return id;
    }

    private static String sign(String ts, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TestSystem.HMAC_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((ts + ".").getBytes(StandardCharsets.UTF_8));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    private Api.Res post(byte[] body) throws Exception {
        String ts = Long.toString(system.clock.instant().getEpochSecond());
        return Api.anonymous().withoutCsrf().post("/api/inbound/results", new String(body, StandardCharsets.ISO_8859_1),
                Map.of("X-Timestamp", ts, "X-Signature", sign(ts, body)));
    }

    private static String message(UUID id, UUID op, int seq, String kind, String outcome) {
        return "{\"messageId\":\"%s\",\"operationKey\":\"%s\",\"sequence\":%d,\"kind\":\"%s\",\"outcome\":%s,\"resultCode\":null,\"message\":null,\"producedAt\":\"%s\"}"
                .formatted(id, op, seq, kind, outcome == null ? "null" : "\"" + outcome + "\"", Instant.parse("2026-12-21T09:00:00Z"));
    }

    @Test
    void aCrashAfterTheRawSaveLeavesTheRecordReceivedAndReprocessingAppliesItExactlyOnce() throws Exception {
        UUID task = newTask();
        UUID messageId = UUID.randomUUID();
        byte[] body = message(messageId, task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
        system.inboundFaults.crashAfterRawSave(1);

        assertThat(post(body).status()).isGreaterThanOrEqualTo(500);

        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from processed_message")).as("not applied, key free").isZero();
        InboundReprocessor reprocessor = system.app().getBean(InboundReprocessor.class);
        assertThat(reprocessor.runOnce()).as("younger than the threshold: left alone").isZero();

        system.clock.advance(Duration.ofSeconds(61));
        assertThat(reprocessor.runOnce()).isEqualTo(1);
        assertThat(reprocessor.runOnce()).as("nothing left").isZero();

        assertThat(system.appCount("select count(*) from processed_message where message_id = ?", messageId)).isEqualTo(1);
        assertThat(system.appCount("select count(*) from inbound_message where status = 'PROCESSED' and decision = 'APPLIED'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from audit_log where task_id = ? and action = 'PROGRESS_ACCEPTED'", task)).isEqualTo(1);
    }

    @Test
    void aStuckRecordIsCheckedAgainstItsReceivedTimeNotTheCurrentTime() throws Exception {
        // a valid message that waited longer than the 300 s window for reprocessing must still be applied
        UUID task = newTask();
        byte[] body = message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
        system.inboundFaults.crashAfterRawSave(1);
        post(body);

        system.clock.advance(Duration.ofHours(1));
        system.app().getBean(InboundReprocessor.class).runOnce();

        assertThat(system.appCount("select count(*) from inbound_message where status = 'PROCESSED'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from inbound_message where quarantine_reason = 'INVALID_SIGNATURE'")).isZero();
    }

    @Test
    void bodyAtExactly64KbIsParsedAndOneByteMoreIsTruncatedIntoQuarantine() throws Exception {
        byte[] atLimit = new byte[64 * 1024];
        java.util.Arrays.fill(atLimit, (byte) 'x');
        Api.Res a = post(atLimit);
        assertThat(a.status()).isEqualTo(200);
        assertThat(system.appCount("select count(*) from inbound_message where quarantine_reason = 'UNPARSEABLE' and octet_length(raw_body) = 65536")).isEqualTo(1);

        byte[] over = new byte[64 * 1024 + 1];
        java.util.Arrays.fill(over, (byte) 'x');
        Api.Res b = post(over);
        assertThat(b.status()).isEqualTo(200);
        assertThat(b.at("/status").asString()).isEqualTo("QUARANTINED");
        assertThat(system.appCount("select count(*) from inbound_message where quarantine_reason = 'PAYLOAD_TOO_LARGE' and octet_length(raw_body) = 65536")).isEqualTo(1);
    }

    @Test
    void bodyAbove1MbIsRefusedWith413AndNotStoredButExactly1MbIsStored() throws Exception {
        byte[] over = new byte[1024 * 1024 + 1];
        java.util.Arrays.fill(over, (byte) 'x');
        Api.Res tooBig = post(over);
        assertThat(tooBig.status()).isEqualTo(413);
        assertThat(tooBig.at("/code").asString()).isEqualTo("PAYLOAD_TOO_LARGE");
        assertThat(system.appCount("select count(*) from inbound_message")).isZero();

        byte[] atLimit = new byte[1024 * 1024];
        java.util.Arrays.fill(atLimit, (byte) 'x');
        assertThat(post(atLimit).status()).isEqualTo(200);
        assertThat(system.appCount("select count(*) from inbound_message where quarantine_reason = 'PAYLOAD_TOO_LARGE'")).isEqualTo(1);
    }

    @Test
    void aSchemaViolationIsQuarantinedWith200() throws Exception {
        UUID task = newTask();
        String noKind = "{\"messageId\":\"%s\",\"operationKey\":\"%s\",\"sequence\":1,\"producedAt\":\"2026-12-21T09:00:00Z\"}".formatted(UUID.randomUUID(), task);
        Api.Res r = post(noKind.getBytes(StandardCharsets.UTF_8));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.at("/status").asString()).isEqualTo("QUARANTINED");
        assertThat(system.appCount("select count(*) from inbound_message where quarantine_reason = 'SCHEMA_VIOLATION'")).isEqualTo(1);
    }
}
