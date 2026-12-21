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
}
