package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Lock order (task first, then outbox), SKIP LOCKED inside the claim transaction, isolation of a failing claim (review PR4). */
class DispatcherLockingTest {

    private DispatchTestSupport s;
    private EmulatorProbe emulator;

    @BeforeEach
    void setUp() {
        s = new DispatchTestSupport();
        emulator = EmulatorProbe.get();
        emulator.setFaults(Map.of("unavailable", false, "executionDelayMs", 0));
    }

    @Test
    void anExpiredLeaseClaimNeverWaitsForATaskThatAnotherTransactionHoldsSoThereIsNoDeadlock() throws Exception {
        UUID id = s.createTask();
        s.system.dispatchFaults.crashAt(DispatchFaultInjector.Point.AFTER_CLAIM, 1);
        s.dispatcher.runOnce();                                  // claimed, "crashed": IN_FLIGHT
        s.system.clock.advance(Duration.ofSeconds(61));          // lease expired

        s.tx.executeWithoutResult(status -> {
            s.tasks.lock(id).orElseThrow();                      // like any transition: the task first ...
            CompletableFuture<Integer> worker = CompletableFuture.supplyAsync(s.dispatcher::runOnce);
            Integer processed;
            try {
                processed = worker.get(5, TimeUnit.SECONDS);     // the claim must skip the locked task, not wait for it
            } catch (Exception e) {
                throw new AssertionError("the claim blocked on a task locked by another transaction", e);
            }
            assertThat(processed).as("the locked task is skipped this pass").isZero();
            s.machine.fire(id, TaskTransition.MANUAL_RETRY, TransitionRequest.by("operator1")); // ... then the outbox record
        });

        assertThat(s.dispatcher.runOnce()).as("next pass: the expired lease is recovered").isGreaterThanOrEqualTo(1);
        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
        assertThat(emulator.submissions(id)).isEqualTo(1);
    }

    @Test
    void aWorkerThatHoldsRowLocksInsideTheClaimDoesNotBlockAnotherWorker() throws Exception {
        UUID a = s.createTask();
        UUID b = s.createTask();
        CountDownLatch paused = s.system.dispatchFaults.pauseInClaim();
        CompletableFuture<Integer> holder = CompletableFuture.supplyAsync(s.dispatcher::runOnce);
        try {
            assertThat(paused.await(5, TimeUnit.SECONDS)).as("worker 1 is inside its claim transaction").isTrue();

            int other = CompletableFuture.supplyAsync(s.dispatcher::runOnce).get(10, TimeUnit.SECONDS); // must not wait for the locks

            assertThat(other).as("worker 2 took the one record that is not locked").isEqualTo(1);
            long done = (emulator.submissions(a) > 0 ? 1 : 0) + (emulator.submissions(b) > 0 ? 1 : 0);
            assertThat(done).as("only the unlocked task was sent while worker 1 still holds its locks").isEqualTo(1);
        } finally {
            s.system.dispatchFaults.release();
        }
        holder.get(10, TimeUnit.SECONDS);
        assertThat(emulator.submissions(a)).isEqualTo(1);
        assertThat(emulator.submissions(b)).isEqualTo(1);
    }

    @Test
    void aClaimThatFailsIsPostponedAndTheRestOfTheQueueIsServed() {
        UUID a = s.createTask();
        UUID b = s.createTask();
        s.system.dispatchFaults.crashAt(DispatchFaultInjector.Point.IN_CLAIM, 1); // the first claim fails inside its transaction

        int processed = s.dispatcher.runOnce();

        assertThat(processed).as("the other task was served in the same pass").isEqualTo(1);
        long accepted = java.util.stream.Stream.of(a, b).filter(id -> s.task(id).state() == TaskState.ACCEPTED).count();
        assertThat(accepted).isEqualTo(1);
        UUID failed = s.task(a).state() == TaskState.ACCEPTED ? b : a;
        assertThat(s.task(failed).state()).isEqualTo(TaskState.PENDING_DISPATCH);
        assertThat(s.outbox("task_id = ? and state = 'PENDING' and consecutive_failures = 1 and last_error is not null and next_attempt_at > ?", failed,
                java.sql.Timestamp.from(s.system.clock.instant()))).as("postponed with the error recorded").isEqualTo(1);

        s.system.clock.advance(Duration.ofSeconds(10));
        assertThat(s.dispatcher.runOnce()).isEqualTo(1);
        assertThat(s.task(failed).state()).isEqualTo(TaskState.ACCEPTED);
    }
}
