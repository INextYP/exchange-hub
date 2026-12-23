package dev.exchangehub.app.support;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;

/**
 * The executor of the reconciliation job in the harness: it queues the job and runs it when the test says so ({@link #runAll()}),
 * so a test sees the RUNNING state deterministically and finishes the job without sleeping or polling (same idea as the
 * dispatcher, which the harness drives with {@code pump()}). The job itself is the real one, on the real database and emulator.
 */
public final class ManualExecutor implements Executor {

    private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();

    @Override
    public void execute(Runnable job) {
        queue.add(job);
    }

    public int queued() {
        return queue.size();
    }

    /** Runs the queued jobs on the calling thread. @return how many */
    public int runAll() {
        int n = 0;
        for (Runnable r = queue.poll(); r != null; r = queue.poll()) {
            r.run();
            n++;
        }
        return n;
    }
}
