package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * PR8, spec §11: the demo profile fills both databases with consistent data on the first start (S-SEED-*). The harness runs
 * without the demo profile; this class restarts the app in {@code test,demo} for its tests (like DemoAcceptanceTest) and
 * back afterwards. The real emulator is used, no mocks.
 */
class DemoSeedAcceptanceTest extends AcceptanceTest {

    private static final int N = 300;

    @AfterAll
    static void backToTheOrdinaryMode() {
        dev.exchangehub.app.support.TestSystem.get().restartApp();
    }

    /** Empty databases (the harness reset), then the app starts in the demo profile and seeds n tasks. */
    private void startSeeded(int n) {
        system.restartApp(Map.of("spring.profiles.active", "test,demo", "exchange-hub.demo.enabled", "true",
                "exchange-hub.demo.seed-tasks", String.valueOf(n)));
    }

    private long app(String sql, Object... args) {
        return system.appCount(sql, args);
    }

    private long emulatorOps(String sql) {
        return system.emulatorCount(sql);
    }

    @Test
    void sSeed1_bothDatabasesGetTheSameTasksInAPlausibleMix() {
        startSeeded(N);

        assertThat(app("select count(*) from tasks")).isEqualTo(N);
        long completed = app("select count(*) from tasks where state = 'COMPLETED'");
        assertThat(completed).as("mostly COMPLETED").isGreaterThan(N * 70 / 100);
        assertThat(app("select count(*) from tasks where state = 'REJECTED'")).isPositive();
        assertThat(app("select count(*) from tasks where state = 'CLOSED_MANUALLY'")).isPositive();
        assertThat(app("select count(*) from tasks where state = 'ACCEPTED'")).isPositive();
        long unfinished = app("select count(*) from tasks where state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN', 'ACCEPTED')");
        assertThat(unfinished).as("about 2 percent unfinished").isBetween((long) (N * 0.01), (long) (N * 0.05));
        assertThat(app("select count(distinct initiator_id) from tasks")).isGreaterThanOrEqualTo(2);
        assertThat(app("select count(distinct operation_type) from tasks")).isEqualTo(3);
        assertThat(app("select count(*) from tasks where created_at < ?::timestamptz", system.clock.instant().minus(java.time.Duration.ofDays(30)).toString()))
                .as("history over about 60 days").isPositive();
        assertThat(app("select count(*) from tasks where created_at > ?::timestamptz", system.clock.instant().toString())).isZero();

        // every task the external system knows by its state has the operation under the same key; the others have none
        Set<String> expectedKnown = new HashSet<>(system.appStrings("""
                select id::text from tasks where
                  (state = 'COMPLETED' and reference not like 'RECON-MISSING%')
                  or (state = 'ACCEPTED' and reference not like 'RECON-MISSING%')
                  or (state = 'REJECTED' and result_outcome = 'FAILED')
                  or (state = 'CLOSED_MANUALLY' and external_verdict <> 'NOT_FOUND')"""));
        Set<String> inEmulator = new HashSet<>(system.emulatorStrings("select operation_key::text from operations"));
        assertThat(inEmulator).isEqualTo(expectedKnown);
        assertThat(emulatorOps("select count(*) from executions")).isEqualTo(emulatorOps("select count(*) from execution_log"));
        assertThat(emulatorOps("select count(*) from (select operation_key from execution_log group by operation_key having count(*) > 1) t")).isZero();

        // outcome by outcome: what the app says is done, the emulator executed with the same result
        for (String key : system.appStrings("select id::text from tasks where state = 'COMPLETED' and reference not like 'RECON-MISSING%' limit 20")) {
            assertThat(emulatorOps("select count(*) from operations where operation_key = '" + key + "' and status = 'COMPLETED' and result_outcome = 'SUCCEEDED'")).isEqualTo(1);
        }
        for (String key : system.appStrings("select id::text from tasks where state = 'REJECTED' and result_outcome = 'FAILED' limit 20")) {
            assertThat(emulatorOps("select count(*) from operations where operation_key = '" + key + "' and status = 'FAILED'")).isEqualTo(1);
        }
    }

    @Test
    void sSeed2_historyIsConsistentInsideTheAppDatabase() {
        startSeeded(N);

        assertThat(app("select count(*) from tasks t where not exists (select 1 from audit_log a where a.task_id = t.id and a.action = 'CREATED')")).isZero();
        // a finished task has the audit of its last transition, attempts and the messages that moved it
        assertThat(app("select count(*) from tasks t where state = 'COMPLETED' and (select count(*) from processed_message p where p.operation_key = t.id) <> 2")).isZero();
        assertThat(app("select count(*) from tasks t where state = 'COMPLETED' and last_sequence <> 2")).isZero();
        assertThat(app("select count(*) from tasks t where state = 'COMPLETED' and not exists (select 1 from audit_log a where a.task_id = t.id and a.action = 'RESULT_SUCCEEDED')")).isZero();
        assertThat(app("select count(*) from tasks t where state <> 'PENDING_DISPATCH' and not exists (select 1 from dispatch_attempt d where d.task_id = t.id)")).isZero();
        // the sequence a task remembers is the highest one it processed
        assertThat(app("select count(*) from tasks t where coalesce(last_sequence, 0) <> coalesce((select max(sequence) from processed_message p where p.operation_key = t.id), 0)")).isZero();
        assertThat(app("select count(*) from processed_message p where not exists (select 1 from inbound_message m where m.id = p.inbound_id and m.message_id = p.message_id)")).isZero();
        // at most one active outbox record per task is enforced by the schema; unfinished tasks that must be driven have one
        assertThat(app("select count(*) from tasks t where state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN') and not exists (select 1 from dispatch_outbox o where o.task_id = t.id and o.state = 'PENDING')")).isZero();
        assertThat(app("select count(*) from audit_log")).isGreaterThan(N * 2L);
        assertThat(app("select count(*) from inbound_message where status = 'QUARANTINED' and resolved_at is null")).isPositive();

        // the operator card of a seeded task shows its history
        String id = system.appStrings("select id::text from tasks where state = 'COMPLETED' and reference not like 'RECON%' limit 1").get(0);
        Api.Res card = Api.as("operator1").get("/api/operator/tasks/" + id);
        assertThat(card.status()).as("%s", card).isEqualTo(200);
        assertThat(card.at("/attempts").size()).isPositive();
        assertThat(card.at("/inboundMessages").size()).isGreaterThanOrEqualTo(2);
        assertThat(card.at("/audit").size()).isGreaterThanOrEqualTo(3);
        assertThat(Api.as("initiator1").get("/api/tasks").at("/totalElements").asLong())
                .isEqualTo(app("select count(*) from tasks t join users u on u.id = t.initiator_id where u.username = 'initiator1'"));
    }

    @Test
    void sSeed3_aSecondStartSeedsNothing() {
        startSeeded(N);
        long tasks = app("select count(*) from tasks");
        long audit = app("select count(*) from audit_log");
        long inbound = app("select count(*) from inbound_message");
        long operations = emulatorOps("select count(*) from operations");

        system.restartApp(Map.of("spring.profiles.active", "test,demo", "exchange-hub.demo.enabled", "true",
                "exchange-hub.demo.seed-tasks", String.valueOf(N * 2)));

        assertThat(app("select count(*) from tasks")).isEqualTo(tasks);
        assertThat(app("select count(*) from audit_log")).isEqualTo(audit);
        assertThat(app("select count(*) from inbound_message")).isEqualTo(inbound);
        assertThat(emulatorOps("select count(*) from operations")).isEqualTo(operations);
    }

    @Test
    void sSeed4_withoutTheDemoProfileOrWithZeroNothingIsSeeded() {
        system.restartApp(Map.of("exchange-hub.demo.seed-tasks", "50")); // test profile only: the seeder bean does not exist
        assertThat(app("select count(*) from tasks")).isZero();
        startSeeded(0);
        assertThat(app("select count(*) from tasks")).isZero();
        assertThat(emulatorOps("select count(*) from operations")).isZero();
    }

    @Test
    void sSeed5_reconciliationOverTheSeedFindsExactlyTheDeliberateDiscrepancies() {
        startSeeded(N);

        JsonNode run = runReconciliation();
        assertThat(run.get("checked").asLong()).as("unfinished, flagged, unverified closed and final of the last 24 hours").isGreaterThan(9);

        Map<String, Long> types = new TreeMap<>();
        Set<String> found = new HashSet<>();
        for (JsonNode item : list(run.get("items"))) {
            types.merge(item.get("type").asString(), 1L, Long::sum);
            found.add(item.get("taskId").asString());
        }
        assertThat(types).containsExactlyEntriesOf(new TreeMap<>(Map.of("MISSING_EXTERNALLY", 4L, "RESULT_NOT_RECEIVED", 3L, "CLOSED_BUT_EXECUTED", 2L)))
                .as("types of the deliberate discrepancies");
        List<String> deliberate = system.appStrings("select id::text from tasks where reference like 'RECON-%'");
        assertThat(found).as("exactly the tasks the seed marked").containsExactlyInAnyOrderElementsOf(deliberate);
        assertThat(run.get("matched").asLong()).isEqualTo(run.get("checked").asLong() - 9);
    }

    @Test
    void sSeed8_healthComponentDemoSeedIsUpWhenTheSeedIsDone() {
        startSeeded(N);
        Api.Res h = Api.anonymous().get("/actuator/health");
        assertThat(h.status()).as("%s", h).isEqualTo(200);
        assertThat(h.at("/components/demoSeed/status").asString()).isEqualTo("UP");
        system.restartApp(Map.of("exchange-hub.demo.seed-tasks", "50")); // without the demo profile there is no such component
        assertThat(Api.anonymous().get("/actuator/health").at("/components/demoSeed").isMissingNode()).isTrue();
    }

    @Test
    void sSeed11_aDownHealthIsHttp503SoComposeWaitsForTheSeed() {
        // CI on PR8: the app container was "healthy" while demoSeed was DOWN — the custom http-mapping (DEGRADED: 200)
        // replaced Spring's defaults, so DOWN and OUT_OF_SERVICE answered 200 and the healthcheck never waited
        var mapper = system.app().getBean(org.springframework.boot.health.actuate.endpoint.HttpCodeStatusMapper.class);
        assertThat(mapper.getStatusCode(org.springframework.boot.health.contributor.Status.DOWN)).isEqualTo(503);
        assertThat(mapper.getStatusCode(org.springframework.boot.health.contributor.Status.OUT_OF_SERVICE)).isEqualTo(503);
        assertThat(mapper.getStatusCode(new org.springframework.boot.health.contributor.Status("DEGRADED"))).isEqualTo(200);
        assertThat(mapper.getStatusCode(org.springframework.boot.health.contributor.Status.UP)).isEqualTo(200);
    }

    @Test
    void sSeed9_bigListsAreNotCountedExactlyButAlwaysHaveANextPageWhileThereIsOne() {
        // H29, PR8: the list count stops at max(1000, offset + size + 1); totalExact tells whether the number is the real one
        startSeeded(2500);
        Api.Res first = Api.as("operator1").get("/api/tasks?size=20");
        assertThat(first.at("/totalElements").asLong()).isEqualTo(1000);
        assertThat(first.at("/totalExact").asBoolean()).isFalse();
        assertThat(first.at("/totalPages").asInt()).isEqualTo(50);
        assertThat(first.at("/items").size()).isEqualTo(20);

        Api.Res last = Api.as("operator1").get("/api/tasks?size=20&page=49");
        assertThat(last.at("/totalExact").asBoolean()).isFalse();
        assertThat(last.at("/totalPages").asInt()).as("one more page after page 49: the pager can go on").isEqualTo(51);

        // a small list is exact
        Api.Res small = Api.as("operator1").get("/api/tasks?size=20&q=RECON");
        assertThat(small.at("/totalExact").asBoolean()).isTrue();
        assertThat(small.at("/totalElements").asLong()).isEqualTo(9);
    }

    @Test
    void sSeed10_aFailedSeedIsVisibleInHealthAndInTheBannerAndTheDispatcherGateIsOpen() {
        // H29: the emulator admin endpoint is unreachable -> nothing is written, the reason is where a reviewer looks
        system.restartApp(Map.of("spring.profiles.active", "test,demo", "exchange-hub.demo.enabled", "true",
                "exchange-hub.demo.seed-tasks", "300", "exchange-hub.emulator.base-url", "http://localhost:9"));
        assertThat(app("select count(*) from tasks")).isZero();
        assertThat(system.app().getBean(dev.exchangehub.app.common.WorkGate.class).isOpen()).isTrue();

        Api.Res h = Api.anonymous().get("/actuator/health");
        assertThat(h.status()).as("the stack still comes up: %s", h).isEqualTo(200);
        assertThat(h.at("/components/demoSeed/status").asString()).isEqualTo("DEGRADED");
        // details are hidden from anonymous callers by design (show-details: never, H11): the reason is in the banner for staff

        Api.Res s = Api.as("supervisor1").get("/api/operator/integration-status");
        assertThat(s.status()).as("%s", s).isEqualTo(200);
        assertThat(s.at("/demoSeedFailure").asString()).contains("nothing was written");

        // H30: an initiator cannot read the integration status, but sees the same explanation on /api/auth/me instead of a bare empty list
        Api.Res me = Api.as("initiator1").get("/api/auth/me");
        assertThat(me.status()).as("%s", me).isEqualTo(200);
        assertThat(me.at("/systemNotice").asString()).contains("nothing was written");
    }

    @Test
    void sSeed6_theDispatcherClaimsNothingWhileTheGateIsClosedAndWorksAfterRelease() {
        // H29, review PR8 #5030728438: the seed closes the gate and opens it when it is done; closed, the real dispatcher claims nothing
        startSeeded(1000);
        var gate = system.app().getBean(dev.exchangehub.app.common.WorkGate.class);
        assertThat(gate.isOpen()).as("the seed has finished, the gate is open").isTrue();
        long pending = app("select count(*) from tasks where state = 'PENDING_DISPATCH'");
        assertThat(pending).isPositive();

        gate.close();
        try {
            assertThat(system.dispatchOnly()).as("a pass over due records with the gate closed").isZero();
            assertThat(app("select count(*) from tasks where state = 'PENDING_DISPATCH'")).isEqualTo(pending);
        } finally {
            gate.release();
        }
        assertThat(system.dispatchOnly()).as("after the release the same pass works").isPositive();
        assertThat(app("select count(*) from tasks where state = 'PENDING_DISPATCH'")).isLessThan(pending);
    }

    @Test
    void sSeed7_theDispatcherAndTheEmulatorRunningOverTheSeedFinishTheInFlightTasksAndLeaveNothingBehind() {
        startSeeded(1000);
        long inFlight = app("select count(*) from tasks where state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN', 'ACCEPTED') and reference not like 'RECON-%'");
        assertThat(inFlight).isPositive();

        advance(java.time.Duration.ofMinutes(15)); // every due time passes, the real workers run (the harness drives them, no sleeping)
        pump();

        assertThat(app("select count(*) from tasks where state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN', 'ACCEPTED') and reference not like 'RECON-%'"))
                .as("the in-flight seeded tasks completed").isZero();
        assertThat(app("select count(*) from audit_log where action = 'EXTERNAL_FORGOT_OPERATION'")).as("nobody was told the operation is unknown").isZero();
        assertThat(app("select count(*) from tasks where discrepancy")).isZero();
        // review PR8 #5030728481 (the callbacks of c9b14c4): only the 8 seeded quarantine rows exist, 2 of them UNKNOWN_OPERATION
        assertThat(app("select count(*) from inbound_message where status = 'QUARANTINED'")).isEqualTo(8);
        assertThat(app("select count(*) from inbound_message where quarantine_reason = 'UNKNOWN_OPERATION'")).isEqualTo(2);

        assertThat(list(runReconciliation().at("/items"))).as("exactly the deliberate ones, after the dispatcher has done its work").hasSize(9);
    }
}
