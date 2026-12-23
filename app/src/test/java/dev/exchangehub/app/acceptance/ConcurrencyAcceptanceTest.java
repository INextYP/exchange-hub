package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.dispatch.Dispatcher;
import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Optimistic locking and in-flight protection for concurrent operator actions. S-RACE-1..3. */
class ConcurrencyAcceptanceTest extends AcceptanceTest {

    @Test
    void sRace1_manualRetryWithStaleVersionIsRejected() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();
        long version = details(id).at("/task/version").asLong();
        Api operator = Api.as("operator1");
        assertThat(operator.post("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", version)).status()).isEqualTo(202);

        Api.Res stale = operator.post("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", version));

        assertThat(stale.status()).as("%s", stale).isEqualTo(409);
        assertThat(stale.at("/code").asString()).isEqualTo("STALE_VERSION");
    }

    @Test
    void sRace2_manualRetryWhileAnAttemptIsInFlightIsRejected() throws Exception {
        UUID id = createTask("CONTRACT-001");
        CountDownLatch paused = system.dispatchFaults.pauseAfterClaim();
        CompletableFuture<Integer> dispatching = CompletableFuture.supplyAsync(() -> system.app().getBean(Dispatcher.class).runOnce());
        try {
            assertThat(paused.await(5, TimeUnit.SECONDS)).as("dispatcher reached the claim point").isTrue();
            long version = details(id).at("/task/version").asLong();

            Api.Res r = Api.as("operator1").post("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", version));

            assertThat(r.status()).as("%s", r).isEqualTo(409);
            assertThat(r.at("/code").asString()).isEqualTo("ATTEMPT_IN_FLIGHT");
        } finally {
            system.dispatchFaults.release();
            dispatching.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void sRace3_closeVersusResultNeverProducesAThirdOutcome() throws Exception {
        setFaults("executionDelayMs", 600_000);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add(createTask("CONTRACT-10" + i));
        }
        pump();
        Api operator = Api.as("operator1");
        List<Long> versions = new ArrayList<>();
        for (UUID id : ids) {
            versions.add(details(id).at("/task/version").asLong());
        }
        // own pool (not the common ForkJoinPool) + barrier: closes and result delivery really start together (review PR1 #10)
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(ids.size() + 1);
        List<CompletableFuture<Api.Res>> closes = new ArrayList<>();
        try (java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(ids.size() + 1)) {
            for (int i = 0; i < ids.size(); i++) {
                UUID id = ids.get(i);
                long version = versions.get(i);
                closes.add(CompletableFuture.supplyAsync(() -> {
                    awaitQuietly(start);
                    return operator.post("/api/operator/tasks/" + id + "/close",
                            Map.of("expectedVersion", version, "reason", "Гонка с результатом"));
                }, pool));
            }
            CompletableFuture<Void> results = CompletableFuture.runAsync(() -> {
                awaitQuietly(start);
                system.advanceAndPump(Duration.ofMinutes(10));
            }, pool);
            results.get(60, TimeUnit.SECONDS);
        }

        for (int i = 0; i < ids.size(); i++) {
            Api.Res close = closes.get(i).get(30, TimeUnit.SECONDS);
            system.pump();
            JsonNode d = details(ids.get(i));
            String state = d.at("/task/state").asString();
            if (close.status() == 200) {
                assertThat(state).as("closed first → stays closed").isEqualTo("CLOSED_MANUALLY");
                assertThat(d.at("/task/discrepancy").asBoolean()).as("late result recorded as discrepancy").isTrue();
            } else {
                assertThat(close.status()).as("%s", close).isEqualTo(409);
                assertThat(state).as("result first → completed, close rejected").isEqualTo("COMPLETED");
            }
        }
    }

    private static void awaitQuietly(java.util.concurrent.CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("start barrier", e);
        }
    }

    @Test
    void sRace4_parallelDispatchersSendEveryTaskExactlyOnce() throws Exception {
        // H10.1: several workers over the same outbox, each task leaves exactly once (SKIP LOCKED + lease, D07).
        // A barrier after the claim makes the parallelism deterministic: the first 4 claims are all held at the same moment.
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ids.add(createTask("CONTRACT-2" + String.format("%02d", i)));
        }
        Dispatcher dispatcher = system.app().getBean(Dispatcher.class);
        int workers = 4;
        system.dispatchFaults.barrierAfterClaim(workers);
        CountDownLatch start = new CountDownLatch(1);
        // one thread per worker: the common ForkJoin pool has fewer threads than workers on a 2-core CI runner
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(workers);
        List<CompletableFuture<Integer>> runs = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            runs.add(CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                int total = 0;
                for (int pass = 0; pass < 50; pass++) {
                    int n = dispatcher.runOnce();
                    if (n == 0) {
                        break;
                    }
                    total += n;
                }
                return total;
            }, pool));
        }
        start.countDown();
        int processed = 0;
        try {
            for (CompletableFuture<Integer> r : runs) {
                processed += r.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(processed).as("every outbox record processed once across all workers").isEqualTo(ids.size());
        assertThat(system.appCount("select count(distinct actor) from dispatch_attempt"))
                .as("at least two distinct workers did the work (the barrier held four claims at once)").isGreaterThanOrEqualTo(2);
        for (UUID id : ids) {
            assertThat(system.appCount("select count(*) from dispatch_attempt where task_id = ?", id))
                    .as("one attempt for %s", id).isEqualTo(1);
            assertThat(emulator.submissions(id)).as("one submit reached the emulator for %s (attempt: %s)", id,
                    system.appStrings("select outcome || ' ' || coalesce(error_class, '') from dispatch_attempt where task_id = '" + id + "'"))
                    .isEqualTo(1);
        }
        pump(); // the emulator executes what it accepted
        for (UUID id : ids) {
            assertThat(emulator.executionCount(id)).as("executed once: %s", id).isEqualTo(1);
        }
    }

    @Test
    void sRace4b_parallelDispatchedTasksAllComplete() throws Exception {
        // The end-to-end half of S-RACE-4, moved here unchanged from sRace4 (review PR4): COMPLETED needs the result push
        // (PR5), so this one stays red until then while sRace4 proves the dispatcher part in CI.
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ids.add(createTask("CONTRACT-2" + String.format("%02d", i)));
        }
        Dispatcher dispatcher = system.app().getBean(Dispatcher.class);
        int workers = 4;
        CountDownLatch start = new CountDownLatch(1);
        // one thread per worker: the common ForkJoin pool has fewer threads than workers on a 2-core CI runner
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(workers);
        List<CompletableFuture<Integer>> runs = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            runs.add(CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                int total = 0;
                for (int pass = 0; pass < 50; pass++) {
                    int n = dispatcher.runOnce();
                    if (n == 0) {
                        break;
                    }
                    total += n;
                }
                return total;
            }, pool));
        }
        start.countDown();
        int processed = 0;
        try {
            for (CompletableFuture<Integer> r : runs) {
                processed += r.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(processed).as("every outbox record processed once across all workers").isEqualTo(ids.size());
        for (UUID id : ids) {
            assertThat(system.appCount("select count(*) from dispatch_attempt where task_id = ?", id))
                    .as("one attempt for %s", id).isEqualTo(1);
            assertThat(emulator.submissions(id)).as("one submit reached the emulator for %s", id).isEqualTo(1);
        }
        pump();
        for (UUID id : ids) {
            assertThat(emulator.executionCount(id)).isEqualTo(1);
            assertThat(state(id)).isEqualTo("COMPLETED");
        }
    }

    @Test
    void sRace5_aClaimedRecordIsInvisibleToAnotherWorker() throws Exception {
        // H10.1: while worker A holds the claim (paused after claim, before the call), worker B must skip it
        UUID id = createTask("CONTRACT-300");
        Dispatcher dispatcher = system.app().getBean(Dispatcher.class);
        CountDownLatch paused = system.dispatchFaults.pauseAfterClaim();
        CompletableFuture<Integer> a = CompletableFuture.supplyAsync(dispatcher::runOnce);
        try {
            assertThat(paused.await(5, TimeUnit.SECONDS)).as("worker A reached the claim point").isTrue();

            int b = dispatcher.runOnce();

            assertThat(b).as("worker B found nothing to do: the record is claimed").isZero();
        } finally {
            system.dispatchFaults.release();
            a.get(10, TimeUnit.SECONDS);
        }
        assertThat(emulator.submissions(id)).isEqualTo(1);
        assertThat(system.appCount("select count(*) from dispatch_attempt where task_id = ?", id)).isEqualTo(1);
    }
}
