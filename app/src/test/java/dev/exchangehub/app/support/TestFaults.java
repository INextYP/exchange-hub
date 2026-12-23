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
        private volatile Point pausePoint;
        private volatile CountDownLatch pauseLatch;
        private volatile CountDownLatch pausedSignal;
        private final java.util.concurrent.atomic.AtomicBoolean paused = new java.util.concurrent.atomic.AtomicBoolean();
        private volatile CountDownLatch barrier;
        private final AtomicInteger barrierArrivals = new AtomicInteger();
        private volatile int barrierParties;

        /** Crash the next {@code times} passes at {@code point}. */
        public void crashAt(Point point, int times) {
            crashAt.set(point);
            remaining.set(times);
        }

        /** Block the dispatcher after claim until {@link #release()} — used to test ATTEMPT_IN_FLIGHT. */
        public CountDownLatch pauseAfterClaim() {
            return pauseAt(Point.AFTER_CLAIM);
        }

        /** Block the first worker inside the claim transaction (row locks held) until {@link #release()}. */
        public CountDownLatch pauseInClaim() {
            return pauseAt(Point.IN_CLAIM);
        }

        /** Block the dispatcher after the HTTP call returned, before its outcome is recorded (no locks held) — S-D03-2. */
        public CountDownLatch pauseAfterCall() {
            return pauseAt(Point.AFTER_CALL);
        }

        private CountDownLatch pauseAt(Point point) {
            pausedSignal = new CountDownLatch(1);
            pauseLatch = new CountDownLatch(1);
            paused.set(false);
            pausePoint = point;
            return pausedSignal;
        }

        /**
         * The first {@code parties} workers that finish their claim wait for each other before calling out, so that
         * all of them hold disjoint claims at the same moment (deterministic parallelism).
         */
        public void barrierAfterClaim(int parties) {
            barrierParties = parties;
            barrierArrivals.set(0);
            barrier = new CountDownLatch(parties);
        }

        public void release() {
            CountDownLatch l = pauseLatch;
            if (l != null) {
                l.countDown();
            }
        }

        public void reset() {
            crashAt.set(null);
            remaining.set(0);
            release();
            pauseLatch = null;
            pausedSignal = null;
            pausePoint = null;
            barrier = null;
        }

        @Override
        public void at(Point point, UUID taskId) {
            CountDownLatch pause = pauseLatch;
            // only the first worker to arrive is held; a second worker must be able to run meanwhile
            if (pause != null && point == pausePoint && paused.compareAndSet(false, true)) {
                pausedSignal.countDown();
                await(pause);
            }
            CountDownLatch b = barrier;
            if (b != null && point == Point.AFTER_CLAIM && barrierArrivals.incrementAndGet() <= barrierParties) {
                b.countDown();
                if (!await(b)) {
                    throw new IllegalStateException("barrier: not all workers claimed in time");
                }
            }
            if (point == crashAt.get() && remaining.getAndDecrement() > 0) {
                throw new SimulatedCrash(point.name());
            }
        }

        private static boolean await(CountDownLatch l) {
            try {
                return l.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    public static final class Inbound implements InboundFaultInjector {
        private final AtomicInteger remaining = new AtomicInteger();

        private final AtomicInteger applyFailures = new AtomicInteger();

        public void crashAfterRawSave(int times) {
            remaining.set(times);
        }

        /** The next {@code times} apply steps fail inside their transaction (H15). */
        public void failApply(int times) {
            applyFailures.set(times);
        }

        public void reset() {
            remaining.set(0);
            applyFailures.set(0);
        }

        @Override
        public void at(Point point) {
            if (point == Point.IN_APPLY) {
                if (applyFailures.getAndDecrement() > 0) {
                    throw new IllegalStateException("simulated apply failure");
                }
                return;
            }
            if (remaining.getAndDecrement() > 0) {
                throw new SimulatedCrash(point.name());
            }
        }
    }

    private TestFaults() { }
}
