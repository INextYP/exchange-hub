package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** D01: client-generated idempotency key; similar-task hint never blocks. docs/scenarios.md S-D01-*, S-CONC-1. */
class IdempotencyAcceptanceTest extends AcceptanceTest {

    @Test
    void sD01_1_replaySameKeySameContentReturnsSameTaskWithoutCreatingANewOne() {
        Api api = Api.as("initiator1");
        UUID key = UUID.randomUUID();
        Map<String, Object> input = taskInput("CONTRACT-001");

        Api.Res first = create(api, key, input);
        Api.Res second = create(api, key, input);

        assertThat(first.status()).as("first: %s", first).isEqualTo(201);
        assertThat(second.status()).as("replay: %s", second).isEqualTo(200);
        assertThat(second.at("/replayed").asBoolean()).isTrue();
        assertThat(second.at("/task/id").asString()).isEqualTo(first.at("/task/id").asString());
        assertThat(system.appCount("select count(*) from tasks")).isEqualTo(1);

        pump();
        UUID id = UUID.fromString(first.at("/task/id").asString());
        assertThat(emulator.submissions(id)).as("emulator saw exactly one submission").isEqualTo(1);
    }

    @Test
    void sD01_2_sameKeyDifferentContentIsRejectedWith422() {
        Api api = Api.as("initiator1");
        UUID key = UUID.randomUUID();
        assertThat(create(api, key, taskInput("CONTRACT-001")).status()).isEqualTo(201);

        Api.Res r = create(api, key, taskInput("CONTRACT-002"));

        assertThat(r.status()).as("%s", r).isEqualTo(422);
        assertThat(r.at("/code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(r.headers().get("content-type")).contains("application/problem+json");
        assertThat(system.appCount("select count(*) from tasks")).isEqualTo(1);
    }

    @Test
    void sD01_2b_normalizedContentCountsAsSame() {
        Api api = Api.as("initiator1");
        UUID key = UUID.randomUUID();
        assertThat(create(api, key, taskInput("ISSUE_CERTIFICATE", "CONTRACT-001", "100.00", "  note ")).status()).isEqualTo(201);

        Api.Res r = create(api, key, taskInput("ISSUE_CERTIFICATE", "CONTRACT-001", "100", "note"));

        assertThat(r.status()).as("100.00 == 100 and trimmed comment are the same content: %s", r).isEqualTo(200);
    }

    @Test
    void sD01_3_newFormWithSameContentCreatesANewTaskAndReturnsSimilarHint() {
        Api api = Api.as("initiator1");
        UUID firstId = createTask(api, taskInput("CONTRACT-001"));
        system.clock.advance(Duration.ofMinutes(5));

        Api.Res r = create(api, UUID.randomUUID(), taskInput("CONTRACT-001"));

        assertThat(r.status()).as("%s", r).isEqualTo(201);
        assertThat(r.at("/task/id").asString()).isNotEqualTo(firstId.toString());
        assertThat(list(r.at("/similar"))).anySatisfy(h -> {
            assertThat(h.get("taskId").asString()).isEqualTo(firstId.toString());
            assertThat(h.get("minutesAgo").asInt()).isEqualTo(5);
        });
        assertThat(system.appCount("select count(*) from tasks")).isEqualTo(2);
    }

    @Test
    void sD01_4_similarCheckBeforeSubmitIsAHintOnly() {
        Api api = Api.as("initiator1");
        UUID firstId = createTask(api, taskInput("CONTRACT-001"));

        Api.Res hint = api.post("/api/tasks/similar", taskInput("CONTRACT-001"));

        assertThat(hint.status()).as("%s", hint).isEqualTo(200);
        assertThat(list(hint.json())).extracting(h -> h.get("taskId").asString()).contains(firstId.toString());
        assertThat(create(api, UUID.randomUUID(), taskInput("CONTRACT-001")).status()).isEqualTo(201);
    }

    @Test
    void sD01_5_similarHintWindowIs30Minutes() {
        Api api = Api.as("initiator1");
        createTask(api, taskInput("CONTRACT-001"));
        system.clock.advance(Duration.ofMinutes(31));

        Api.Res hint = api.post("/api/tasks/similar", taskInput("CONTRACT-001"));

        assertThat(hint.status()).as("%s", hint).isEqualTo(200);
        assertThat(list(hint.json())).isEmpty();
    }

    @Test
    void sD01_6_otherInitiatorsTasksAreNeverSuggested() {
        createTask(Api.as("initiator1"), taskInput("CONTRACT-001"));

        Api.Res hint = Api.as("initiator2").post("/api/tasks/similar", taskInput("CONTRACT-001"));

        assertThat(hint.status()).as("%s", hint).isEqualTo(200);
        assertThat(list(hint.json())).isEmpty();
    }

    @Test
    void sConc1_twentyParallelRequestsWithOneKeyCreateExactlyOneTask() throws Exception {
        Api api = Api.as("initiator1");
        UUID key = UUID.randomUUID();
        Map<String, Object> input = taskInput("CONTRACT-777");
        // own pool of 20 threads + start barrier: all requests leave together (review PR1 #10)
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(20);
        List<Callable<Api.Res>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> {
                start.await();
                return create(api, key, input);
            });
        }

        List<Api.Res> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (Future<Api.Res> f : pool.invokeAll(calls)) {
                results.add(f.get());
            }
        }

        assertThat(results).extracting(Api.Res::status).containsOnly(201, 200);
        assertThat(results).filteredOn(r -> r.status() == 201).hasSize(1);
        assertThat(results).extracting(r -> r.at("/task/id").asString()).containsOnly(results.getFirst().at("/task/id").asString());
        assertThat(system.appCount("select count(*) from tasks")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from dispatch_outbox")).isEqualTo(1);
    }
}
