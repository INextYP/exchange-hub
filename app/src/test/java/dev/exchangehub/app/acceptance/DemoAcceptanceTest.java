package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.TestSystem;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** H21: server side of the «Демо-сценарии» screen — roles, kill switch, one-button scenarios, audit. S-DEMO-*. */
class DemoAcceptanceTest extends AcceptanceTest {

    private static final List<String> SCENARIOS = List.of("LOST_RESPONSE", "UNAVAILABLE", "DUPLICATE_DELIVERY", "DELAYED_RESULT",
            "REJECTED", "RESULT_AFTER_MANUAL_CLOSE", "GARBAGE_MESSAGE", "MISSING_EXTERNALLY");

    /**
     * H24: only this class runs the app in the demo profile (demo beans exist only there) with DEMO_ENABLED on; every other
     * acceptance test runs the ordinary mode with test secrets, so a difference between the profiles cannot hide a defect.
     */
    private static final Map<String, String> DEMO = Map.of("spring.profiles.active", "test,demo", "exchange-hub.demo.enabled", "true");

    @BeforeAll
    static void demoProfileOn() {
        TestSystem.get().restartApp(DEMO);
    }

    @AfterAll
    static void backToTheOrdinaryMode() {
        TestSystem.get().restartApp();
    }

    private static Api.Res run(Api api, String scenario) {
        return api.post("/api/demo/scenarios/" + scenario + "/run", null);
    }

    private static boolean isOn(JsonNode v) {
        return v.isBoolean() ? v.asBoolean() : v.asLong() > 0;
    }

    /** totalElements of initiator1's task list; fails when the field is missing, so a wrong pointer cannot pass silently. */
    private static long initiatorTaskCount() {
        JsonNode total = Api.as("initiator1").get("/api/tasks").at("/totalElements");
        assertThat(total.isMissingNode()).as("TaskPage.totalElements is present").isFalse();
        return total.asLong();
    }

    private static UUID taskOf(Api.Res run) {
        assertThat(run.status()).as("%s", run).isEqualTo(200);
        return UUID.fromString(run.at("/taskId").asString());
    }

    @Test
    void sDemo1_onlyTheOperatorChangesDemoStateAndSupervisorMayReadExecutions() {
        UUID id = createTask("CONTRACT-001");
        pump();
        Api initiator = Api.as("initiator1");
        Api supervisor = Api.as("supervisor1");
        Api anonymous = Api.anonymous();
        anonymous.get("/api/auth/csrf");
        for (Api who : List.of(initiator, supervisor)) {
            assertThat(who.get("/api/demo/faults").status()).isEqualTo(403);
            assertThat(who.put("/api/demo/faults", Map.of("unavailable", true)).status()).isEqualTo(403);
            assertThat(who.post("/api/demo/faults/reset", null).status()).isEqualTo(403);
            assertThat(who.post("/api/demo/tasks/" + id + "/forget", null).status()).isEqualTo(403);
            assertThat(who.post("/api/demo/inject-garbage", null).status()).isEqualTo(403);
            assertThat(who.get("/api/demo/scenarios").status()).isEqualTo(403);
            assertThat(run(who, "LOST_RESPONSE").status()).isEqualTo(403);
        }
        assertThat(anonymous.post("/api/demo/faults/reset", null).status()).isEqualTo(401);
        assertThat(emulator.faults().at("/unavailable").asBoolean()).as("nothing changed").isFalse();

        Api.Res read = supervisor.get("/api/demo/tasks/" + id + "/executions");
        assertThat(read.status()).as("%s", read).isEqualTo(200);
        assertThat(read.at("/executionCount").asInt()).isEqualTo(1);
        assertThat(Api.as("operator1").get("/api/demo/tasks/" + id + "/executions").status()).isEqualTo(200);
        assertThat(initiator.get("/api/demo/tasks/" + id + "/executions").status()).isEqualTo(403);
    }

    @Test
    void sDemo2_whenDemoIsDisabledEveryDemoRouteAnswers404DemoDisabled() {
        UUID id = createTask("CONTRACT-001");
        system.restartApp(Map.of("spring.profiles.active", "test,demo", "exchange-hub.demo.enabled", "false")); // second layer: profile on, flag off
        try {
            Api op = Api.as("operator1");
            List<Api.Res> answers = List.of(op.get("/api/demo/faults"), op.put("/api/demo/faults", Map.of()),
                    op.post("/api/demo/faults/reset", null), op.post("/api/demo/tasks/" + id + "/forget", null),
                    op.post("/api/demo/inject-garbage", null), op.get("/api/demo/scenarios"), run(op, "REJECTED"),
                    Api.as("supervisor1").get("/api/demo/tasks/" + id + "/executions"));
            for (Api.Res r : answers) {
                assertThat(r.status()).as("%s", r).isEqualTo(404);
                assertThat(r.at("/code").asString()).isEqualTo("DEMO_DISABLED");
            }
        } finally {
            system.restartApp(DEMO);
        }
    }

    @Test
    void sDemo3_theCatalogueHasEightScenariosWithTextsAndWhatToWatch() {
        Api.Res r = Api.as("operator1").get("/api/demo/scenarios");
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(list(r.json())).extracting(s -> s.get("id").asString()).containsExactlyElementsOf(SCENARIOS);
        for (JsonNode s : list(r.json())) {
            assertThat(s.get("title").asString()).isNotBlank();
            assertThat(s.get("decision").asString()).matches("D0[1-8](/D0[1-8])?");
            assertThat(s.get("description").asString()).isNotBlank();
            assertThat(list(s.get("watch"))).as("watch of %s", s.get("id")).isNotEmpty();
        }
    }

    @Test
    void sDemo4_everyScenarioCreatesATaskOfInitiator1AndSwitchesItsFaultOnFromAResetState() {
        Api op = Api.as("operator1");
        Map<String, String> fault = Map.of("LOST_RESPONSE", "/loseResponseNext", "UNAVAILABLE", "/unavailable",
                "DUPLICATE_DELIVERY", "/duplicateDeliveryNext", "DELAYED_RESULT", "/resultDelayMs",
                "RESULT_AFTER_MANUAL_CLOSE", "/executionDelayMs", "MISSING_EXTERNALLY", "/executionDelayMs");
        for (String s : SCENARIOS) {
            Api.Res r = run(op, s);
            assertThat(r.status()).as("%s: %s", s, r).isEqualTo(200);
            assertThat(r.at("/scenarioId").asString()).isEqualTo(s);
            assertThat(r.at("/message").asString()).as("message of %s", s).isNotBlank();
            if (s.equals("GARBAGE_MESSAGE")) {
                assertThat(r.at("/taskId").isNull()).isTrue();
            } else if (s.equals("REJECTED")) {
                // no global switch: the emulator rejects this task by its reference (sDemo12)
                UUID id = UUID.fromString(r.at("/taskId").asString());
                assertThat(Api.as("initiator1").get("/api/tasks/" + id).at("/reference").asString()).startsWith("REJECT");
                assertThat(emulator.faults().at("/rejectContentNext").asInt()).isZero();
            } else {
                UUID id = UUID.fromString(r.at("/taskId").asString());
                assertThat(Api.as("initiator1").get("/api/tasks/" + id).status()).as("%s: owned by initiator1", s).isEqualTo(200);
                assertThat(Api.as("initiator2").get("/api/tasks/" + id).status()).isEqualTo(404);
                JsonNode applied = emulator.faults().json();
                JsonNode reported = r.at("/faults");
                assertThat(isOn(reported.at(fault.get(s)))).as("%s fault in response", s).isTrue();
                assertThat(isOn(applied.at(fault.get(s)))).as("%s fault on the emulator", s).isTrue();
            }
        }
        // a run starts from a clean state: the switch of the previous scenario does not survive
        run(op, "UNAVAILABLE");
        assertThat(emulator.faults().at("/unavailable").asBoolean()).isTrue();
        run(op, "DUPLICATE_DELIVERY");
        assertThat(emulator.faults().at("/unavailable").asBoolean()).isFalse();
        assertThat(emulator.faults().at("/duplicateDeliveryNext").asInt()).isEqualTo(1);
    }

    @Test
    void sDemo5_lostResponseScenarioEndsCompletedAndTheEmulatorExecutedOnce() {
        Api op = Api.as("operator1");
        UUID id = taskOf(run(op, "LOST_RESPONSE"));
        system.dispatchOnly(); // the response is lost after execution
        assertThat(state(id)).isEqualTo("OUTCOME_UNKNOWN");
        system.clock.advance(Duration.ofSeconds(3));
        system.dispatchOnly(); // status check recovers
        pump();
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
        Api.Res count = op.get("/api/demo/tasks/" + id + "/executions");
        assertThat(count.at("/executionCount").asInt()).isEqualTo(1);
        assertThat(count.at("/submissions").asInt()).isEqualTo(1);
        assertThat(count.at("/operationKey").asString()).isEqualTo(id.toString());
    }

    @Test
    void sDemo6_rejectedScenarioRaisesActionRequiredForInitiator1() {
        UUID id = taskOf(run(Api.as("operator1"), "REJECTED"));
        pump();
        assertThat(state(id)).isEqualTo("REJECTED");
        Api.Res mine = Api.as("initiator1").get("/api/tasks?actionRequired=true");
        assertThat(list(mine.at("/items"))).extracting(t -> t.get("id").asString()).containsExactly(id.toString());
    }

    /**
     * Fresh-clone check of the README path (2026-12-24): right after start the seeded tasks still being submitted took the
     * global «reject next» switch, so the scenario task completed and a seeded one was rejected. The scenario task must be
     * the one rejected, whatever else is being submitted at that moment.
     */
    @Test
    void sDemo12_rejectedScenarioRejectsItsOwnTaskEvenWhenAnotherSubmitGoesFirst() {
        UUID other = createTask(Api.as("initiator2"), taskInput("OTHER-BEFORE-DEMO"));
        UUID id = taskOf(run(Api.as("operator1"), "REJECTED"));
        pump();
        assertThat(state(id)).as("the scenario task").isEqualTo("REJECTED");
        assertThat(state(other)).as("a task submitted at the same time").isNotEqualTo("REJECTED");
    }

    @Test
    void sDemo7_delayedResultKeepsAcceptedWithTheHintThenCompletes() {
        UUID id = taskOf(run(Api.as("operator1"), "DELAYED_RESULT"));
        pump();
        advance(Duration.ofSeconds(5));
        JsonNode accepted = initiatorView(id);
        assertThat(accepted.at("/userStatus/code").asString()).isEqualTo("ACCEPTED_BY_EXTERNAL");
        assertThat(accepted.at("/userStatus/hint").asString()).isNotBlank();
        advance(Duration.ofMinutes(5));
        assertThat(state(id)).isEqualTo("COMPLETED");
        assertThat(emulator.executionCount(id)).isEqualTo(1);
    }

    @Test
    void sDemo8_scenarioRunsAndEveryChangeAreAuditedWithTheOperatorAsActor() {
        Api op = Api.as("operator1");
        UUID id = taskOf(run(op, "DELAYED_RESULT")); // a scenario that switches a fault on (REJECTED no longer does, sDemo12)
        assertThat(op.put("/api/demo/faults", Map.of("duplicateDeliveryNext", 2)).status()).isEqualTo(200);
        assertThat(op.post("/api/demo/faults/reset", null).status()).isEqualTo(200);
        assertThat(op.post("/api/demo/inject-garbage", null).status()).isEqualTo(202);
        UUID missing = taskOf(run(op, "MISSING_EXTERNALLY"));
        pump();
        assertThat(op.post("/api/demo/tasks/" + missing + "/forget", null).status()).isEqualTo(204);

        Api.Res r = Api.as("supervisor1").get("/api/audit?size=100&actor=operator1");
        List<JsonNode> entries = list(r.at("/items"));
        assertThat(entries).extracting(e -> e.get("action").asString())
                .contains("DEMO_SCENARIO_RUN", "DEMO_FAULTS_SET", "DEMO_FAULTS_RESET", "DEMO_INJECT_GARBAGE", "DEMO_FORGET");
        JsonNode run = entries.stream().filter(e -> e.get("action").asString().equals("DEMO_SCENARIO_RUN")
                && e.at("/details/scenarioId").asString().equals("DELAYED_RESULT")).findFirst().orElseThrow();
        assertThat(run.at("/taskId").asString()).isEqualTo(id.toString());
        assertThat(run.at("/details/scenarioId").asString()).isEqualTo("DELAYED_RESULT");
        assertThat(run.at("/details/taskId").asString()).isEqualTo(id.toString());
        assertThat(run.at("/details/faults/resultDelayMs").asLong()).isPositive();
    }

    @Test
    void sDemo9_forgetInjectGarbageAndFaultsProxyWorkAgainstTheRealEmulator() {
        Api op = Api.as("operator1");
        UUID id = taskOf(run(op, "MISSING_EXTERNALLY"));
        pump();
        assertThat(state(id)).isEqualTo("ACCEPTED");
        assertThat(op.post("/api/demo/tasks/" + id + "/forget", null).status()).isEqualTo(204);
        assertThat(op.post("/api/demo/tasks/" + UUID.randomUUID() + "/forget", null).status()).isEqualTo(404);
        assertThat(emulator.status(id).status()).as("the emulator no longer knows the operation").isEqualTo(404);

        assertThat(op.post("/api/demo/inject-garbage", null).status()).isEqualTo(202);
        pump();
        assertThat(list(op.get("/api/operator/quarantine").at("/items"))).hasSize(1);

        Api.Res put = op.put("/api/demo/faults", Map.of("duplicateDeliveryNext", 2, "unavailable", true));
        assertThat(put.status()).as("%s", put).isEqualTo(200);
        assertThat(op.get("/api/demo/faults").at("/duplicateDeliveryNext").asInt()).isEqualTo(2);
        assertThat(emulator.faults().at("/unavailable").asBoolean()).isTrue();
        assertThat(op.put("/api/demo/faults", Map.of("noSuchSwitch", 1)).status()).isEqualTo(400);
        Api.Res reset = op.post("/api/demo/faults/reset", null);
        assertThat(reset.at("/unavailable").asBoolean()).isFalse();
        assertThat(emulator.faults().at("/duplicateDeliveryNext").asInt()).isZero();
    }

    @Test
    void sDemo10_anUnreachableEmulatorIsAnHonest503() {
        Api op = Api.as("operator1");
        createTask("CONTRACT-001"); // something exists already, so the count is not trivially zero
        long before = initiatorTaskCount();
        system.emulator().close();
        try {
            for (Api.Res r : List.of(op.get("/api/demo/faults"), op.post("/api/demo/faults/reset", null),
                    op.post("/api/demo/inject-garbage", null), run(op, "REJECTED"))) {
                assertThat(r.status()).as("%s", r).isEqualTo(503);
            }
            assertThat(initiatorTaskCount()).as("no task created by a failed run").isEqualTo(before);
        } finally {
            system.restartEmulator();
        }
    }

    @Test
    void sDemo11_aScenarioTaskIsMarkedAndItsCreationIsAuditedUnderTheOperatorNotTheInitiator() {
        // H22: the journal must not claim that initiator1 created a task the operator's button created
        UUID normal = createTask("CONTRACT-001");
        Api op = Api.as("operator1");
        UUID id = taskOf(run(op, "LOST_RESPONSE"));

        assertThat(initiatorView(id).at("/demoScenario").asString()).isEqualTo("LOST_RESPONSE");
        assertThat(initiatorView(id).at("/initiator").asString()).isEqualTo("initiator1");
        assertThat(op.get("/api/operator/tasks/" + id).at("/task/demoScenario").asString()).isEqualTo("LOST_RESPONSE");
        JsonNode registry = op.get("/api/tasks?size=50").json();
        assertThat(list(registry.at("/items"))).filteredOn(t -> t.get("id").asString().equals(id.toString()))
                .singleElement().satisfies(t -> assertThat(t.get("demoScenario").asString()).isEqualTo("LOST_RESPONSE"));
        assertThat(list(Api.as("initiator1").get("/api/tasks?size=50").at("/items"))).filteredOn(t -> t.get("id").asString().equals(id.toString()))
                .singleElement().satisfies(t -> assertThat(t.get("demoScenario").asString()).isEqualTo("LOST_RESPONSE"));

        Api supervisor = Api.as("supervisor1");
        JsonNode created = list(supervisor.get("/api/audit?size=100&taskId=" + id).at("/items")).stream()
                .filter(e -> e.get("action").asString().equals("CREATED")).findFirst().orElseThrow();
        assertThat(created.get("actor").asString()).isEqualTo("operator1");
        assertThat(created.at("/details/scenarioId").asString()).isEqualTo("LOST_RESPONSE");
        JsonNode ran = list(supervisor.get("/api/audit?size=100&actor=operator1").at("/items")).stream()
                .filter(e -> e.get("action").asString().equals("DEMO_SCENARIO_RUN")).findFirst().orElseThrow();
        assertThat(ran.get("actor").asString()).isEqualTo("operator1");
        assertThat(ran.at("/details/scenarioId").asString()).isEqualTo("LOST_RESPONSE");
        assertThat(list(supervisor.get("/api/audit?size=100&actor=initiator1").at("/items")))
                .noneMatch(e -> id.toString().equals(e.path("taskId").asString(null)) && e.get("action").asString().equals("CREATED"));

        // a task the initiator creates is not marked and is audited under the initiator
        assertThat(initiatorView(normal).at("/demoScenario").isNull()).isTrue();
        JsonNode own = list(supervisor.get("/api/audit?size=100&taskId=" + normal).at("/items")).stream()
                .filter(e -> e.get("action").asString().equals("CREATED")).findFirst().orElseThrow();
        assertThat(own.get("actor").asString()).isEqualTo("initiator1");
    }
}
