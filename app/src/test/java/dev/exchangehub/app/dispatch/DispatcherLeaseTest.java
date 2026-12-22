package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.tasks.TaskState;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Spec §4.3 "lease fencing", §7.4: the outcome of a worker that lost its lease is history only, never a state change. */
class DispatcherLeaseTest {

    private DispatchTestSupport s;
    private EmulatorProbe emulator;

    @BeforeEach
    void setUp() {
        s = new DispatchTestSupport();
        emulator = EmulatorProbe.get();
        emulator.setFaults(java.util.Map.of("executionDelayMs", 0)); // run executions at once, no other fault
    }

    @Test
    void aWorkerThatLostItsLeaseRecordsLeaseLostAndChangesNothing() throws Exception {
        UUID id = s.createTask();
        CountDownLatch paused = s.system.dispatchFaults.pauseAfterClaim();
        CompletableFuture<Integer> slowWorker = CompletableFuture.supplyAsync(s.dispatcher::runOnce);
        try {
            assertThat(paused.await(5, TimeUnit.SECONDS)).isTrue();
            s.system.clock.advance(Duration.ofSeconds(61)); // the slow worker's lease (60 s) is over

            int takenOver = s.dispatcher.runOnce();         // another worker: T4, status check 404, T5, submit, ACCEPTED

            assertThat(takenOver).isGreaterThanOrEqualTo(1);
            assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
            long versionBefore = s.task(id).version();
            assertThat(emulator.submissions(id)).isEqualTo(1);

            s.system.dispatchFaults.release();              // the slow worker now sends its submit and tries to record it
            slowWorker.get(10, TimeUnit.SECONDS);

            assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
            assertThat(s.task(id).version()).as("the late outcome changed nothing").isEqualTo(versionBefore);
            List<String> outcomes = s.system.appStrings("select outcome from dispatch_attempt where task_id = '" + id + "' order by started_at, id");
            assertThat(outcomes).contains("LEASE_LOST");
            assertThat(s.outbox("task_id = ? and state in ('PENDING', 'IN_FLIGHT')", id)).as("one active record").isEqualTo(1);
            assertThat(emulator.submissions(id)).as("the late submit is a duplicate for the emulator").isEqualTo(2);
            s.system.pump();
            assertThat(emulator.executionCount(id)).as("never executed twice").isEqualTo(1);
        } finally {
            s.system.dispatchFaults.release();
        }
    }

    @Test
    void anExpiredSubmitLeaseTurnsTheTaskIntoUnknownOutcomeAndAStatusCheckComesFirst() {
        UUID id = s.createTask();
        s.system.dispatchFaults.crashAt(dev.exchangehub.app.dispatch.DispatchFaultInjector.Point.AFTER_CALL, 1);
        s.dispatcher.runOnce();                              // sent, then "crashed" before recording

        s.system.clock.advance(Duration.ofSeconds(61));
        s.dispatcher.runOnce();

        List<String> kinds = s.system.appStrings("select kind from dispatch_attempt where task_id = '" + id + "' order by started_at, id");
        assertThat(kinds).containsExactly("SUBMIT", "STATUS_CHECK");
        assertThat(s.system.appStrings("select outcome from dispatch_attempt where task_id = '" + id + "' order by started_at, id"))
                .containsExactly("LEASE_EXPIRED", "FOUND");
        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
        assertThat(emulator.submissions(id)).isEqualTo(1);
    }

    @Test
    void aProgressMessageFromAStatusCheckGoesThroughTheSingleApplyEntryPoint() {
        emulator.setFaults(java.util.Map.of("executionDelayMs", 600_000)); // accepted, PROGRESS exists, no result
        UUID id = s.createTask();
        s.system.dispatchFaults.crashAt(dev.exchangehub.app.dispatch.DispatchFaultInjector.Point.AFTER_CALL, 1);
        s.dispatcher.runOnce();
        s.system.clock.advance(Duration.ofSeconds(61));

        s.dispatcher.runOnce(); // status check: latestResult is PROGRESS (sequence 1)

        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
        assertThat(s.task(id).lastSequence()).as("applied like a pushed message").isEqualTo(1);
        assertThat(s.system.appCount("select count(*) from processed_message where operation_key = ? and source = 'STATUS_CHECK' and sequence = 1", id))
                .isEqualTo(1);
    }
}
