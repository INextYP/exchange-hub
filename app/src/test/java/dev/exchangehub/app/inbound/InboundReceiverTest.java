package dev.exchangehub.app.inbound;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.TestSystem;
import dev.exchangehub.app.tasks.ExternalMessages;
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
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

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
    void aStuckRecordIsReprocessedAfterALongerWaitThanTheSignatureWindow() throws Exception {
        // a valid message that waited longer than the 300 s window for reprocessing must still be applied: the signature was
        // checked on receipt (H14) and is not checked again
        UUID task = newTask();
        byte[] body = message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
        system.inboundFaults.crashAfterRawSave(1);
        post(body);

        system.clock.advance(Duration.ofHours(1));
        system.app().getBean(InboundReprocessor.class).runOnce();

        assertThat(system.appCount("select count(*) from inbound_message where status = 'PROCESSED'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from inbound_message")).as("reprocessing adds no rows").isEqualTo(1);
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

    /** The real receiver wired to a {@link ExternalMessages} whose {@code apply} fails for the given operation key. */
    private InboundReceiver receiverFailingFor(UUID operationKey, RuntimeException failure) {
        return receiverFailingFor(operationKey, failure, Integer.MAX_VALUE);
    }

    /** As above, but only the first {@code times} calls fail; later ones go to the real implementation. */
    private InboundReceiver receiverFailingFor(UUID operationKey, RuntimeException failure, int times) {
        var ctx = system.app();
        ExternalMessages real = ctx.getBean(ExternalMessages.class);
        ExternalMessages failing = Mockito.mock(ExternalMessages.class, AdditionalAnswers.delegatesTo(real));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        Mockito.doAnswer(inv -> {
            if (calls.getAndIncrement() < times) {
                throw failure;
            }
            return real.apply(inv.getArgument(0));
        }).when(failing).apply(Mockito.argThat(m -> m != null && operationKey.equals(m.operationKey())));
        return new InboundReceiver(ctx.getBean(InboundProperties.class), ctx.getBean(SignatureVerifier.class), InboundFaultInjector.NONE,
                ctx.getBean(SignatureRejections.class), failing, ctx.getBean(JdbcClient.class), system.clock, ctx.getBean(PlatformTransactionManager.class));
    }

    private static void receive(InboundReceiver receiver, byte[] body, long epochSecond) throws Exception {
        String ts = Long.toString(epochSecond);
        receiver.receive(body, "application/json", ts, sign(ts, body), "127.0.0.1");
    }

    private static InboundReceiver.Receipt receiveOk(InboundReceiver receiver, byte[] body, long epochSecond) throws Exception {
        String ts = Long.toString(epochSecond);
        return receiver.receive(body, "application/json", ts, sign(ts, body), "127.0.0.1");
    }

    @Test
    void aFailureInApplyIsAnswered200ReceivedAndTheRowIsScheduledForRetry() throws Exception {
        // H15: a stored message never gets 4xx or 5xx; INVALID_TRANSITION does not heal by redelivery
        UUID task = newTask();
        InboundReceiver receiver = receiverFailingFor(task, ApiException.conflict("INVALID_TRANSITION", "no such transition"));
        byte[] body = message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);

        InboundReceiver.Receipt receipt = receiveOk(receiver, body, system.clock.instant().getEpochSecond());

        assertThat(receipt.status()).isEqualTo("RECEIVED");
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED' and process_attempts = 1 and next_process_at > ?",
                java.sql.Timestamp.from(system.clock.instant()))).isEqualTo(1);
        assertThat(system.appCount("select count(*) from processed_message")).as("the apply transaction rolled back").isZero();
    }

    @Test
    void aMessageThatKeepsFailingIsQuarantinedAfterTheMaximumOfAttemptsAndNotPickedUpAgain() throws Exception {
        UUID task = newTask();
        InboundReceiver receiver = receiverFailingFor(task, ApiException.conflict("INVALID_TRANSITION", "no such transition"));
        byte[] body = message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
        receiveOk(receiver, body, system.clock.instant().getEpochSecond()); // attempt 1
        var ctx = system.app();
        InboundReprocessor reprocessor = new InboundReprocessor(ctx.getBean(JdbcClient.class), system.clock, ctx.getBean(InboundProperties.class), receiver);
        int max = ctx.getBean(InboundProperties.class).maxProcessAttempts();

        for (int attempt = 2; attempt < max; attempt++) {
            system.clock.advance(Duration.ofMinutes(11));
            assertThat(reprocessor.runOnce()).isZero();
            assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED' and process_attempts = ?", attempt)).isEqualTo(1);
        }
        system.clock.advance(Duration.ofMinutes(11));
        assertThat(reprocessor.runOnce()).as("the last attempt moves it to quarantine").isEqualTo(1);

        assertThat(system.appCount("select count(*) from inbound_message where status = 'QUARANTINED' and quarantine_reason = 'PROCESSING_FAILED' "
                + "and quarantine_detail like '%INVALID_TRANSITION%'")).isEqualTo(1);
        system.clock.advance(Duration.ofDays(1));
        assertThat(reprocessor.runOnce()).as("never retried again").isZero();
        assertThat(system.appCount("select count(*) from processed_message")).isZero();
        Quarantine.Page page = ctx.getBean(Quarantine.class).page(false, 0, 10);
        assertThat(page.items()).extracting(Quarantine.Item::reason).containsExactly("PROCESSING_FAILED");
    }

    @Test
    void aMessageThatFailsOnceIsAppliedExactlyOnceByTheReprocessor() throws Exception {
        UUID task = newTask();
        InboundReceiver receiver = receiverFailingFor(task, ApiException.conflict("INVALID_TRANSITION", "transient"), 1);
        byte[] body = message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
        assertThat(receiveOk(receiver, body, system.clock.instant().getEpochSecond()).status()).isEqualTo("RECEIVED");
        var ctx = system.app();
        InboundReprocessor reprocessor = new InboundReprocessor(ctx.getBean(JdbcClient.class), system.clock, ctx.getBean(InboundProperties.class), receiver);

        system.clock.advance(Duration.ofMinutes(2));
        assertThat(reprocessor.runOnce()).isEqualTo(1);
        assertThat(reprocessor.runOnce()).isZero();

        assertThat(system.appCount("select count(*) from inbound_message where status = 'PROCESSED' and decision = 'APPLIED'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from processed_message")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from audit_log where task_id = ? and action = 'PROGRESS_ACCEPTED'", task)).isEqualTo(1);
    }

    @Test
    void aFailureToStoreTheRawMessageIs503AndNothingIsKept() throws Exception {
        // the simplest honest way: the transaction manager used for the raw insert refuses to open a transaction, as when the
        // database is down. The signature check before it needs no database, so a valid message reaches the insert.
        var ctx = system.app();
        PlatformTransactionManager broken = Mockito.mock(PlatformTransactionManager.class);
        Mockito.when(broken.getTransaction(Mockito.any())).thenThrow(new org.springframework.transaction.CannotCreateTransactionException("db down"));
        InboundReceiver receiver = new InboundReceiver(ctx.getBean(InboundProperties.class), ctx.getBean(SignatureVerifier.class), InboundFaultInjector.NONE,
                ctx.getBean(SignatureRejections.class), ctx.getBean(ExternalMessages.class), ctx.getBean(JdbcClient.class), system.clock, broken);
        byte[] body = message(UUID.randomUUID(), newTask(), 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);

        ApiException e = org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
                () -> receiveOk(receiver, body, system.clock.instant().getEpochSecond()));

        assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(e.code()).isEqualTo("INBOUND_STORE_FAILED");
        assertThat(system.appCount("select count(*) from inbound_message")).isZero();
    }

    @Test
    void aStuckRowThatKeepsFailingDoesNotBlockANewerOneAndIsRetriedWithBackoff() throws Exception {
        UUID bad = newTask();
        UUID good = newTask();
        InboundReceiver failing = receiverFailingFor(bad, new IllegalStateException("boom"));
        system.inboundFaults.crashAfterRawSave(2);
        for (UUID op : new UUID[] {bad, good}) {
            byte[] body = message(UUID.randomUUID(), op, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
            post(body); // both stay RECEIVED (crash after the raw save), the bad one is older
            system.clock.advance(Duration.ofSeconds(1));
        }
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED'")).isEqualTo(2);
        system.clock.advance(Duration.ofSeconds(61));
        var ctx = system.app();
        InboundReprocessor reprocessor = new InboundReprocessor(ctx.getBean(JdbcClient.class), system.clock, ctx.getBean(InboundProperties.class), failing, 1);

        assertThat(reprocessor.runOnce()).as("batch of 1: the oldest (bad) row fails").isZero();
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED' and process_attempts = 1 and next_process_at > ?",
                java.sql.Timestamp.from(system.clock.instant()))).as("pushed back with a backoff").isEqualTo(1);
        assertThat(reprocessor.runOnce()).as("the older row is not due: the newer one is taken").isEqualTo(1);
        assertThat(system.appCount("select count(*) from inbound_message where status = 'PROCESSED'")).isEqualTo(1);

        system.clock.advance(Duration.ofSeconds(31));
        assertThat(reprocessor.runOnce()).as("due again, fails again").isZero();
        assertThat(system.appCount("select count(*) from inbound_message where status = 'RECEIVED' and process_attempts = 2")).isEqualTo(1);
    }

    @Test
    void twoInstancesRunningTheReprocessorAtTheSameTimeProcessAStuckRowOnce() throws Exception {
        UUID task = newTask();
        system.inboundFaults.crashAfterRawSave(1);
        post(message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8));
        system.clock.advance(Duration.ofSeconds(61));
        InboundReprocessor reprocessor = system.app().getBean(InboundReprocessor.class);

        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Integer> run = () -> {
                barrier.await();
                return reprocessor.runOnce();
            };
            var a = pool.submit(run);
            var b = pool.submit(run);
            assertThat(a.get() + b.get()).as("exactly one of the two claims the row").isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(system.appCount("select count(*) from processed_message")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from audit_log where task_id = ? and action = 'PROGRESS_ACCEPTED'", task)).isEqualTo(1);
    }

    private static String warnLines(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test
    void aRejectedMessageIncrementsTheMetricAndLogsOneLineWithoutTheBody() throws Exception {
        // H14.3: the attack is visible in the metrics and in the log, and the log never carries the body
        MeterRegistry meters = system.app().getBean(MeterRegistry.class);
        double before = meters.counter("inbound.signature.rejected", "reason", "signature").count();
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SignatureRejections.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String marker = "SECRET-BODY-MARKER-" + UUID.randomUUID();
            byte[] body = ("{\"note\":\"" + marker + "\"}").getBytes(StandardCharsets.UTF_8);
            String ts = Long.toString(system.clock.instant().getEpochSecond());

            Api.Res r = Api.anonymous().withoutCsrf().post("/api/inbound/results", new String(body, StandardCharsets.ISO_8859_1),
                    Map.of("X-Timestamp", ts, "X-Signature", "sha256=" + "0".repeat(64)));

            assertThat(r.status()).isEqualTo(401);
            assertThat(meters.counter("inbound.signature.rejected", "reason", "signature").count()).isEqualTo(before + 1);
            assertThat(warnLines(appender)).contains("reason=signature").contains("bodyBytes=" + body.length).doesNotContain(marker);
            assertThat(appender.list).as("one line per rejection").hasSize(1);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void valuesFromTheRequestCannotBreakTheLogLine() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SignatureRejections.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            system.app().getBean(SignatureRejections.class).record(SignatureVerifier.Result.MISSING_HEADERS, "1.2.3.4",
                    "a\nb\rc\u0085d\u2028e\u2029f\u0000g", 3);

            String line = warnLines(appender);
            assertThat(line).contains("a?b?c?d?e?f?g").doesNotContain("\n").doesNotContain("\u0085").doesNotContain("\u2028").doesNotContain("\u2029");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void anOperatorReprocessClaimsTheRowSoTheBackgroundReprocessorCannotApplyItAtTheSameTime() throws Exception {
        UUID task = newTask();
        var ctx = system.app();
        byte[] body = message(UUID.randomUUID(), task, 1, "PROGRESS", null).getBytes(StandardCharsets.UTF_8);
        system.inboundFaults.failApply(Integer.MAX_VALUE);
        assertThat(post(body).status()).isEqualTo(200);
        InboundReprocessor reprocessor = ctx.getBean(InboundReprocessor.class);
        for (int i = 0; i < ctx.getBean(InboundProperties.class).maxProcessAttempts(); i++) {
            system.clock.advance(Duration.ofMinutes(11));
            reprocessor.runOnce();
        }
        Quarantine quarantine = ctx.getBean(Quarantine.class);
        UUID id = quarantine.page(false, 0, 10).items().getFirst().id();
        system.inboundFaults.reset(); // the defect is fixed

        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.atomic.AtomicBoolean operatorDone = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger backgroundApplied = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var operator = pool.submit(() -> {
                start.await();
                try {
                    return quarantine.reprocess(id, "operator1", "Defect fixed, processing again").status();
                } finally {
                    operatorDone.set(true);
                }
            });
            var background = pool.submit(() -> {
                start.await();
                do {
                    backgroundApplied.addAndGet(reprocessor.runOnce());
                } while (!operatorDone.get());
                return null;
            });
            assertThat(operator.get()).as("the operator's own processing applied it").isEqualTo("APPLIED");
            background.get();
        } finally {
            pool.shutdownNow();
        }

        assertThat(backgroundApplied.get()).as("the lease keeps the background reprocessor away").isZero();
        assertThat(system.appCount("select count(*) from processed_message")).as("applied once").isEqualTo(1);
        assertThat(system.appCount("select count(*) from audit_log where task_id = ? and action = 'PROGRESS_ACCEPTED'", task)).isEqualTo(1);
    }
}
