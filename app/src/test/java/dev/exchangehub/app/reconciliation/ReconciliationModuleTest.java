package dev.exchangehub.app.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.support.TestSystem;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.reconciliation.ReconciliationRepository.ItemRow;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The service against the real database and the real emulator: the unavailable path and the stale check. */
class ReconciliationModuleTest {

    private final TestSystem system = TestSystem.get();
    private final EmulatorProbe emulator = EmulatorProbe.get();
    private Reconciliations service;

    @BeforeEach
    void setUp() {
        system.reset();
        emulator.resetFaults();
        service = system.app().getBean(Reconciliations.class);
    }

    @AfterEach
    void tearDown() {
        emulator.resetFaults();
    }

    private UUID task() {
        UUID id = UUID.randomUUID();
        system.app().getBean(TaskStateMachine.class).create(new NewTask(id, UUID.nameUUIDFromBytes("initiator1".getBytes()), "initiator1",
                UUID.randomUUID(), "0".repeat(64), OperationType.ISSUE_CERTIFICATE, "CONTRACT-001", new BigDecimal("100.00"), null)).orElseThrow();
        return id;
    }

    /** H30/H31: the start returns a RUNNING run; the harness executor runs the job on demand; the result is the last completed run. */
    private ReconciliationViews.Run run() {
        ReconciliationViews.Run started = service.start("operator1");
        assertThat(started.status()).isEqualTo("RUNNING");
        assertThat(system.reconciliationJobs.runAll()).isEqualTo(1);
        ReconciliationViews.State state = service.latest();
        assertThat(state.currentAttempt()).isNull();
        assertThat(state.lastCompleted().id()).isEqualTo(started.id());
        assertThat(state.lastCompleted().status()).isEqualTo("COMPLETED");
        return state.lastCompleted();
    }

    @Test
    void unavailableExternalSystemEndsTheRunAsFailedAndStoresNoItems() {
        task();
        assertThat(emulator.setFaults(Map.of("unavailable", true)).status()).isEqualTo(200);

        ReconciliationViews.Run started = service.start("operator1");
        system.reconciliationJobs.runAll();
        ReconciliationViews.State state = service.latest();

        assertThat(state.lastCompleted()).isNull();
        assertThat(state.currentAttempt().id()).isEqualTo(started.id());
        assertThat(state.currentAttempt().status()).isEqualTo("FAILED");
        assertThat(state.currentAttempt().failure()).isNotBlank();
        assertThat(system.appCount("select count(*) from reconciliation_item")).isZero();
        assertThat(system.appCount("select count(*) from audit_log where action = 'RECONCILIATION_RUN'")).isZero();
    }

    /** The guard is in the database (another instance, another connection), not a flag in this JVM. */
    @Test
    void aRunHeldByAnotherSessionBlocksTheStartAndLeavesNothingBehind() throws Exception {
        UUID other = UUID.randomUUID();
        system.appExecute("insert into reconciliation_run (id, started_at, started_by) values ('" + other + "', '2026-12-21T09:00:00Z', 'operator2')");
        var db = system.appDb();
        java.sql.Connection c = java.sql.DriverManager.getConnection(db.url(), db.user(), db.password());
        try (var st = c.createStatement()) {
            st.execute("select pg_advisory_lock(" + Reconciliations.LOCK_KEY + ")"); // "the other instance" is alive: it holds the lock
            String pid;
            try (var rs = st.executeQuery("select pg_backend_pid()")) { rs.next(); pid = rs.getString(1); }

            assertThatThrownBy(() -> service.start("operator1")).isInstanceOfSatisfying(ApiException.class, e -> {
                assertThat(e.status().value()).isEqualTo(409);
                assertThat(e.code()).isEqualTo("RECONCILIATION_RUNNING");
                assertThat(e.extensions()).containsEntry("runId", other);
            });
            assertThat(system.appCount("select count(*) from reconciliation_run")).isEqualTo(1);
            assertThat(system.reconciliationJobs.queued()).isZero();
            // "the other instance" dies. Closing a JDBC connection does not wait for the server to end the session, so the
            // lock could still be held for a moment (CI flake, final pass of PR9): end the backend and wait for it to be gone
            assertThat(system.appStrings("select pg_terminate_backend(" + pid + ", 10000)")).containsExactly("t");
        } finally {
            try {
                c.close();
            } catch (java.sql.SQLException alreadyEnded) {
                // the backend was ended above: the driver reports that it could not close the connection cleanly
            }
        }
        // its session is gone, so is its lock: the row it left is an interrupted run and the new start goes through
        ReconciliationViews.Run started = service.start("operator1");
        assertThat(started.status()).isEqualTo("RUNNING");
        assertThat(system.appCount("select count(*) from reconciliation_run where finished_at is null")).isEqualTo(1);
        system.reconciliationJobs.runAll();
        assertThat(system.appCount("select count(*) from audit_log where action = 'RECONCILIATION_FAILED' and details->>'runId' = '" + other + "'")).isEqualTo(1);
    }

    @Test
    void latestWithoutARunIsEmptyNotAnError() {
        ReconciliationViews.State state = service.latest();
        assertThat(state.lastCompleted()).isNull();
        assertThat(state.currentAttempt()).isNull();
    }

    /** H31: the status is a column with its own consistency rules, not an encoding in counters. */
    @Test
    void theDatabaseRejectsAnInconsistentRunRow() {
        String base = "insert into reconciliation_run (id, started_at, finished_at, status, failure, started_by) values ('" + UUID.randomUUID() + "', now(), ";
        assertThatThrownBy(() -> system.appExecute(base + "now(), 'RUNNING', null, 'x')")).as("RUNNING with an end").isNotNull();
        assertThatThrownBy(() -> system.appExecute(base + "null, 'COMPLETED', null, 'x')")).as("COMPLETED without an end").isNotNull();
        assertThatThrownBy(() -> system.appExecute(base + "now(), 'FAILED', null, 'x')")).as("FAILED without a reason").isNotNull();
        assertThatThrownBy(() -> system.appExecute(base + "now(), 'DONE', null, 'x')")).as("unknown status").isNotNull();
        assertThat(system.appCount("select count(*) from reconciliation_run")).isZero();
    }

    @Test
    void aRunWithoutDifferencesIsStoredAndAudited() {
        task(); // pending, unknown externally: nothing to compare
        var run = run();
        assertThat(run.items()).isEmpty();
        assertThat(run.checked()).isEqualTo(1);
        assertThat(service.latest().lastCompleted().id()).isEqualTo(run.id());
        assertThat(system.appCount("select count(*) from audit_log where action = 'RECONCILIATION_RUN' and actor = 'operator1'")).isEqualTo(1);
    }

    @Test
    void unknownItemIs404() {
        assertThatThrownBy(() -> service.act("operator1", UUID.randomUUID(), "ACKNOWLEDGE", 0L, "x"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    private UUID acceptedButUnknownExternally() {
        UUID id = task();
        system.app().getBean(TaskStateMachine.class).fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));
        return id;
    }

    private ItemRow findItem(ReconciliationViews.Run run, UUID taskId, String type) {
        return run.items().stream().filter(i -> i.taskId().equals(taskId) && i.type().equals(type)).findFirst()
                .map(i -> repo().findItem(i.id()).orElseThrow()).orElse(null);
    }

    private ReconciliationRepository repo() {
        return system.app().getBean(ReconciliationRepository.class);
    }

    private void acknowledged(UUID taskId, String type, String ourState, String externalState, Integer count) {
        UUID run = UUID.randomUUID();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        repo().insertRun(run, now, now, "COMPLETED", null, "operator1", 1, 0);
        UUID item = UUID.randomUUID();
        repo().insertItem(new ItemRow(item, run, taskId, type, ourState, externalState, count, 1, List.of("ACKNOWLEDGE"), null, null, null));
        assertThat(repo().resolve(item, "ACKNOWLEDGE", "operator1", now, "seen")).isTrue();
    }

    @Test
    void aChangedTaskMakesTheRowStale() {
        UUID id = acceptedButUnknownExternally();
        var run = run();
        var item = run.items().stream().filter(i -> i.taskId().equals(id)).findFirst().orElseThrow();
        assertThat(item.type()).isEqualTo("MISSING_EXTERNALLY");
        system.app().getBean(TaskStateMachine.class).fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("closed for the test"));

        assertThatThrownBy(() -> service.act("operator1", item.id(), "RETRY_SEND", item.taskVersion(), "x"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("RECONCILIATION_STALE");
                });
    }

    @Test
    void anAcknowledgedRowHidesOnlyTheSameEvidence() {
        UUID id = acceptedButUnknownExternally();
        // another type for the same task does not hide the finding
        acknowledged(id, "MULTIPLE_EXECUTIONS", "ACCEPTED", "COMPLETED", 2);
        assertThat(findItem(run(), id, "MISSING_EXTERNALLY")).as("a different type is not suppressed").isNotNull();

        // the same type with other evidence (a grown count, another external state) does not hide it either
        acknowledged(id, "MISSING_EXTERNALLY", "ACCEPTED", "COMPLETED", 3);
        assertThat(findItem(run(), id, "MISSING_EXTERNALLY")).as("other evidence re-surfaces").isNotNull();

        // exactly the same evidence (our state, no external operation) stays acknowledged
        acknowledged(id, "MISSING_EXTERNALLY", "ACCEPTED", null, null);
        assertThat(findItem(run(), id, "MISSING_EXTERNALLY")).as("same evidence is suppressed").isNull();
    }
}
