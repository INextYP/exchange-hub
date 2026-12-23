package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** H17: operator actions — server-side roles, concurrent clicks, audit of every action, reprocessing of a quarantined message. */
class OperatorActionsAcceptanceTest extends AcceptanceTest {

    private record Action(String path, Map<String, Object> body) { }

    private UUID quarantinedGarbage() {
        Api.Res r = postInbound("{ not json at all", true);
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        return UUID.fromString(list(Api.as("operator1").get("/api/operator/quarantine").at("/items")).getFirst().get("id").asString());
    }

    private List<JsonNode> auditBy(String actor) {
        Api.Res r = Api.as("supervisor1").get("/api/audit?size=100&actor=" + actor);
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        return list(r.at("/items"));
    }

    @Test
    void sOp1_everyOperatorActionChecksTheRoleOnTheServer() {
        // H17.1: each mutating operator route is enforced server-side; initiator and supervisor 403, anonymous 401, nothing changes
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        long version = details(id).at("/task/version").asLong();
        UUID quarantineId = quarantinedGarbage();
        UUID someItem = UUID.randomUUID();
        List<Action> actions = List.of(
                new Action("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", version, "comment", "попытка не оператора")),
                new Action("/api/operator/tasks/" + id + "/close", Map.of("expectedVersion", version, "reason", "попытка не оператора")),
                new Action("/api/operator/tasks/" + id + "/resolve-discrepancy",
                        Map.of("expectedVersion", version, "resolution", "ACKNOWLEDGE", "comment", "попытка не оператора")),
                new Action("/api/operator/tasks/" + id + "/acknowledge-rejection", Map.of("expectedVersion", version, "comment", "попытка не оператора")),
                new Action("/api/operator/quarantine/" + quarantineId + "/resolve", Map.of("comment", "попытка не оператора")),
                new Action("/api/operator/quarantine/" + quarantineId + "/reprocess", Map.of("comment", "попытка не оператора")),
                new Action("/api/reconciliation/runs", Map.of()),
                new Action("/api/reconciliation/items/" + someItem + "/actions",
                        Map.of("action", "ACKNOWLEDGE", "expectedVersion", version, "comment", "попытка не оператора")));

        Api initiator = Api.as("initiator1");
        Api supervisor = Api.as("supervisor1");
        Api anonymous = Api.anonymous();
        anonymous.get("/api/auth/csrf"); // a valid CSRF token, so the answer is about authentication, not CSRF
        for (Action a : actions) {
            Api.Res i = initiator.post(a.path(), a.body());
            assertThat(i.status()).as("initiator on %s: %s", a.path(), i).isEqualTo(403);
            assertThat(i.at("/code").asString()).as("initiator on %s", a.path()).isEqualTo("FORBIDDEN");
            Api.Res s = supervisor.post(a.path(), a.body());
            assertThat(s.status()).as("supervisor (read-only) on %s: %s", a.path(), s).isEqualTo(403);
            Api.Res n = anonymous.post(a.path(), a.body());
            assertThat(n.status()).as("anonymous on %s: %s", a.path(), n).isEqualTo(401);
        }

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("ACCEPTED");
        assertThat(d.at("/task/version").asLong()).as("no action got through").isEqualTo(version);
        assertThat(list(Api.as("operator1").get("/api/operator/quarantine").at("/items"))).hasSize(1);
        Api.Res latestRun = Api.as("operator1").get("/api/reconciliation/runs/latest");
        assertThat(latestRun.status()).isEqualTo(200);
        assertThat(latestRun.at("/lastCompleted").isNull() && latestRun.at("/currentAttempt").isNull()).as("no reconciliation was started: %s", latestRun).isTrue();
        assertThat(auditBy("initiator1")).noneMatch(e -> e.path("toState").asString("").equals("CLOSED_MANUALLY"));
        // logins are audited too (S-SEC-6); apart from them the supervisor left no trace: none of the actions got through
        assertThat(auditBy("supervisor1")).allSatisfy(e -> assertThat(e.get("action").asString()).isEqualTo("LOGIN"));
    }

    @Test
    void sOp2_twoOperatorsActOnTheSameTaskAtOnceAndExactlyOneActionWins() throws Exception {
        // H17.5: same version, same moment; one action applies, the other gets 409 STALE_VERSION with a readable explanation
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        long version = details(id).at("/task/version").asLong();
        Api first = Api.as("operator1");
        Api second = Api.as("operator2");
        CyclicBarrier start = new CyclicBarrier(2);
        List<CompletableFuture<Api.Res>> calls = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            calls.add(CompletableFuture.supplyAsync(() -> {
                await(start);
                return first.post("/api/operator/tasks/" + id + "/close", Map.of("expectedVersion", version, "reason", "Закрывает первый оператор"));
            }, pool));
            calls.add(CompletableFuture.supplyAsync(() -> {
                await(start);
                return second.post("/api/operator/tasks/" + id + "/close", Map.of("expectedVersion", version, "reason", "Закрывает второй оператор"));
            }, pool));
            List<Api.Res> results = calls.stream().map(CompletableFuture::join).toList();

            assertThat(results).filteredOn(r -> r.status() == 200).as("%s", results).hasSize(1);
            Api.Res loser = results.stream().filter(r -> r.status() != 200).findFirst().orElseThrow();
            assertThat(loser.status()).as("%s", loser).isEqualTo(409);
            assertThat(loser.at("/code").asString()).isEqualTo("STALE_VERSION");
            assertThat(loser.at("/detail").asString("")).as("a human-readable explanation that the task has changed")
                    .containsIgnoringCase("измен");
        }
        List<JsonNode> closes = list(details(id).at("/audit")).stream()
                .filter(e -> "CLOSED_MANUALLY".equals(e.path("toState").asString(""))).toList();
        assertThat(closes).as("exactly one close is recorded").hasSize(1);

        // and a retry with the version both operators saw is rejected the same way, the task stays as the winner left it
        Api.Res late = second.post("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", version));
        assertThat(late.status()).as("%s", late).isEqualTo(409);
        assertThat(late.at("/code").asString()).isIn("STALE_VERSION", "INVALID_TRANSITION");
        assertThat(state(id)).isEqualTo("CLOSED_MANUALLY");
    }

    @Test
    void sOp3_everyOperatorActionIsAuditedWithActorTimeAndReason() {
        // H17.6: who, when and why for each operator action
        setFaults("executionDelayMs", 600_000);
        UUID retried = createTask("CONTRACT-001");
        UUID rejected = createTask("CONTRACT-002");
        UUID closedThenResult = createTask("CONTRACT-003");
        pump();
        Api op = Api.as("operator1");

        Api.Res retry = op.post("/api/operator/tasks/" + retried + "/retry",
                Map.of("expectedVersion", details(retried).at("/task/version").asLong(), "comment", "Аудит: повтор по запросу"));
        assertThat(retry.status()).as("%s", retry).isEqualTo(202);
        Api.Res close = op.post("/api/operator/tasks/" + retried + "/close",
                Map.of("expectedVersion", details(retried).at("/task/version").asLong(), "reason", "Аудит: закрыто вручную"));
        assertThat(close.status()).as("%s", close).isEqualTo(200);

        assertThat(postInbound(resultMessage(UUID.randomUUID(), rejected, 2, "RESULT", "FAILED"), true).status()).isEqualTo(200);
        Api.Res ack = op.post("/api/operator/tasks/" + rejected + "/acknowledge-rejection",
                Map.of("expectedVersion", details(rejected).at("/task/version").asLong(), "comment", "Аудит: отказ просмотрен"));
        assertThat(ack.status()).as("%s", ack).isEqualTo(200);

        assertThat(op.post("/api/operator/tasks/" + closedThenResult + "/close",
                Map.of("expectedVersion", details(closedThenResult).at("/task/version").asLong(), "reason", "Аудит: закрыто до результата"))
                .status()).isEqualTo(200);
        assertThat(postInbound(resultMessage(UUID.randomUUID(), closedThenResult, 2, "RESULT", "SUCCEEDED"), true).status()).isEqualTo(200);
        Api.Res resolve = op.post("/api/operator/tasks/" + closedThenResult + "/resolve-discrepancy",
                Map.of("expectedVersion", details(closedThenResult).at("/task/version").asLong(), "resolution", "ACCEPT_EXTERNAL_RESULT",
                        "comment", "Аудит: принят внешний результат"));
        assertThat(resolve.status()).as("%s", resolve).isEqualTo(200);

        UUID garbage = quarantinedGarbage();
        assertThat(op.post("/api/operator/quarantine/" + garbage + "/resolve", Map.of("comment", "Аудит: мусор разобран")).status())
                .isEqualTo(200);

        Map<String, UUID> expected = new java.util.LinkedHashMap<>();
        expected.put("Аудит: повтор по запросу", retried);
        expected.put("Аудит: закрыто вручную", retried);
        expected.put("Аудит: отказ просмотрен", rejected);
        expected.put("Аудит: закрыто до результата", closedThenResult);
        expected.put("Аудит: принят внешний результат", closedThenResult);
        expected.put("Аудит: мусор разобран", null);
        List<JsonNode> entries = auditBy("operator1");
        String now = now().toString();
        expected.forEach((reason, taskId) -> assertThat(entries).as("audit entry for '%s'", reason).anySatisfy(e -> {
            assertThat(e.get("reason").asString()).isEqualTo(reason);
            assertThat(e.get("actor").asString()).isEqualTo("operator1");
            assertThat(e.get("action").asString()).isNotBlank();
            assertThat(java.time.Instant.parse(e.get("at").asString())).as("at, by the injected clock").isEqualTo(java.time.Instant.parse(now));
            if (taskId != null) {
                assertThat(e.get("taskId").asString()).isEqualTo(taskId.toString());
            }
        }));
    }

    @Test
    void sOp4_discrepancyResolutionsAndReconciliationActionsAreAuditedToo() {
        // H17.6, the actions sOp3 does not cover: T15 (keep closed), T19 (acknowledge), a reconciliation item action
        setFaults("executionDelayMs", 600_000);
        UUID keepClosed = createTask("CONTRACT-001");
        UUID acknowledged = createTask("CONTRACT-002");
        UUID forgotten = createTask("CONTRACT-003");
        pump();
        Api op = Api.as("operator1");

        assertThat(op.post("/api/operator/tasks/" + keepClosed + "/close",
                Map.of("expectedVersion", details(keepClosed).at("/task/version").asLong(), "reason", "Закрыто до результата")).status()).isEqualTo(200);
        assertThat(postInbound(resultMessage(UUID.randomUUID(), keepClosed, 2, "RESULT", "FAILED"), true).status()).isEqualTo(200);
        Api.Res keep = op.post("/api/operator/tasks/" + keepClosed + "/resolve-discrepancy",
                Map.of("expectedVersion", details(keepClosed).at("/task/version").asLong(), "resolution", "KEEP_CLOSED",
                        "comment", "Аудит: оставлено закрытым"));
        assertThat(keep.status()).as("%s", keep).isEqualTo(200);

        assertThat(postInbound(resultMessage(UUID.randomUUID(), acknowledged, 2, "RESULT", "SUCCEEDED"), true).status()).isEqualTo(200);
        assertThat(postInbound(resultMessage(UUID.randomUUID(), acknowledged, 3, "RESULT", "FAILED"), true).status()).isEqualTo(200);
        assertThat(details(acknowledged).at("/task/discrepancy").asBoolean()).as("a contradicting second result flags the task").isTrue();
        Api.Res ack = op.post("/api/operator/tasks/" + acknowledged + "/resolve-discrepancy",
                Map.of("expectedVersion", details(acknowledged).at("/task/version").asLong(), "resolution", "ACKNOWLEDGE",
                        "comment", "Аудит: расхождение принято к сведению"));
        assertThat(ack.status()).as("%s", ack).isEqualTo(200);

        assertThat(emulator.forget(forgotten).status()).isEqualTo(204);
        JsonNode row = list(runReconciliation().at("/items")).stream()
                .filter(i -> i.get("taskId").asString().equals(forgotten.toString())).findFirst().orElseThrow();
        Api.Res item = op.post("/api/reconciliation/items/" + row.get("id").asString() + "/actions",
                Map.of("action", "RETRY_SEND", "expectedVersion", row.get("taskVersion").asLong(), "comment", "Аудит: повторная отправка по сверке"));
        assertThat(item.status()).as("%s", item).isEqualTo(200);

        Map<String, UUID> expected = new java.util.LinkedHashMap<>();
        expected.put("Аудит: оставлено закрытым", keepClosed);
        expected.put("Аудит: расхождение принято к сведению", acknowledged);
        expected.put("Аудит: повторная отправка по сверке", forgotten);
        List<JsonNode> entries = auditBy("operator1");
        expected.forEach((reason, taskId) -> assertThat(entries).as("audit entry for '%s'", reason).anySatisfy(e -> {
            assertThat(e.get("reason").asString()).isEqualTo(reason);
            assertThat(e.get("actor").asString()).isEqualTo("operator1");
            assertThat(e.get("taskId").asString()).isEqualTo(taskId.toString());
            assertThat(java.time.Instant.parse(e.get("at").asString())).as("at, by the injected clock").isEqualTo(now());
        }));
    }

    @Test
    void sD05_16_operatorReprocessesAProcessingFailedMessageAfterTheDefectIsFixed() {
        // H16 / H17.4: a result stuck in PROCESSING_FAILED is not left lying there; reprocessing is audited
        setFaults("executionDelayMs", 600_000);
        UUID id = createTask("CONTRACT-001");
        pump();
        var reprocessor = system.app().getBean(dev.exchangehub.app.inbound.InboundReprocessor.class);
        system.inboundFaults.failApply(Integer.MAX_VALUE);
        assertThat(postInbound(resultMessage(UUID.randomUUID(), id, 2, "RESULT", "SUCCEEDED"), true).status()).isEqualTo(200);
        for (int i = 0; i < 10; i++) {
            system.clock.advance(java.time.Duration.ofMinutes(11));
            reprocessor.runOnce();
        }
        Api op = Api.as("operator1");
        JsonNode item = list(op.get("/api/operator/quarantine").at("/items")).stream()
                .filter(q -> "PROCESSING_FAILED".equals(q.get("reason").asString())).findFirst().orElseThrow();
        UUID garbage = quarantinedGarbage();

        Api.Res notAllowed = op.post("/api/operator/quarantine/" + garbage + "/reprocess", Map.of("comment", "Мусор не обрабатывают повторно"));
        assertThat(notAllowed.status()).as("%s", notAllowed).isEqualTo(409);
        assertThat(notAllowed.at("/code").asString()).isEqualTo("REPROCESS_NOT_ALLOWED");
        Api.Res noComment = op.post("/api/operator/quarantine/" + item.get("id").asString() + "/reprocess", Map.of("comment", ""));
        assertThat(noComment.status()).as("%s", noComment).isEqualTo(422);

        system.inboundFaults.reset(); // the defect is fixed
        Api.Res again = op.post("/api/operator/quarantine/" + item.get("id").asString() + "/reprocess",
                Map.of("comment", "Дефект исправлен, обрабатываем повторно"));

        assertThat(again.status()).as("%s", again).isEqualTo(200);
        assertThat(again.at("/status").asString()).isEqualTo("APPLIED");
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(system.appCount("select count(*) from processed_message where operation_key = ? and sequence = 2", id)).isEqualTo(1);
        assertThat(list(op.get("/api/operator/quarantine").at("/items")))
                .noneMatch(q -> q.get("id").asString().equals(item.get("id").asString()));
        assertThat(auditBy("operator1")).anySatisfy(e -> {
            assertThat(e.get("action").asString()).isEqualTo("QUARANTINE_REPROCESSED");
            assertThat(e.get("reason").asString()).isEqualTo("Дефект исправлен, обрабатываем повторно");
        });
        Api.Res twice = op.post("/api/operator/quarantine/" + item.get("id").asString() + "/reprocess", Map.of("comment", "Ещё раз, по ошибке"));
        assertThat(twice.status()).as("%s", twice).isEqualTo(409);
        assertThat(twice.at("/code").asString()).isIn("ALREADY_RESOLVED", "REPROCESS_NOT_ALLOWED");
    }

    private static void await(CyclicBarrier b) {
        try {
            b.await(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
