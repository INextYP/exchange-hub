package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.tasks.TaskState;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * SKIP LOCKED inside the claim transaction and isolation of a failing claim (review PR4). The lock order itself is not
 * proven by a race (it would flip between green and red) but structurally: {@code LockingStructureTest}.
 */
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
