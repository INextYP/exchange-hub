package dev.exchangehub.app.support;

import dev.exchangehub.app.dispatch.DispatchFaultInjector;
import dev.exchangehub.app.inbound.InboundFaultInjector;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Controllable crash points registered into the app context by {@link TestSystem}. */
public final class TestFaults {

    /** Thrown to simulate a process crash at an injection point. */
    public static final class SimulatedCrash extends RuntimeException {
        public SimulatedCrash(String where) {
            super("simulated crash at " + where);
        }
    }

    public static final class Dispatch implements DispatchFaultInjector {
        private final AtomicReference<Point> crashAt = new AtomicReference<>();
        private final AtomicInteger remaining = new AtomicInteger();
        private volatile CountDownLatch pauseAtClaim;
        private volatile CountDownLatch pausedSignal;
        private final java.util.concurrent.atomic.AtomicBoolean claimPaused = new java.util.concurrent.atomic.AtomicBoolean();

        /** Crash the next {@code times} passes at {@code point}. */
        public void crashAt(Point point, int times) {
            crashAt.set(point);
            remaining.set(times);
        }

        /** Block the dispatcher after claim until {@link #release()} — used to test ATTEMPT_IN_FLIGHT. */
        public CountDownLatch pauseAfterClaim() {
            pausedSignal = new CountDownLatch(1);
            pauseAtClaim = new CountDownLatch(1);
            claimPaused.set(false);
            return pausedSignal;
        }

        public void release() {
            CountDownLatch l = pauseAtClaim;
            if (l != null) {
                l.countDown();
            }
        }

        public void reset() {
            crashAt.set(null);
            remaining.set(0);
            release();
            pauseAtClaim = null;
            pausedSignal = null;
        }

        @Override
        public void at(Point point, UUID taskId) {
            CountDownLatch pause = pauseAtClaim;
            // only the first worker to claim is held; a second worker must be able to run meanwhile (lease takeover tests)
            if (point == Point.AFTER_CLAIM && pause != null && claimPaused.compareAndSet(false, true)) {
                pausedSignal.countDown();
                try {
                    pause.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (point == crashAt.get() && remaining.getAndDecrement() > 0) {
                throw new SimulatedCrash(point.name());
            }
        }
    }

    public static final class Inbound implements InboundFaultInjector {
        private final AtomicInteger remaining = new AtomicInteger();

        public void crashAfterRawSave(int times) {
            remaining.set(times);
        }

        public void reset() {
            remaining.set(0);
        }

        @Override
        public void at(Point point) {
            if (remaining.getAndDecrement() > 0) {
                throw new SimulatedCrash(point.name());
            }
        }
    }

    private TestFaults() { }
}
