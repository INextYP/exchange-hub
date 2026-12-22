package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.TaskState;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * D05 at module level, without the operator API: the attention flag by threshold through the Clock, retries that never
 * stop, a permanent rejection that is not retried. Real dispatcher, real emulator, no sleeping.
 */
class DispatcherRetryTest {

    private DispatchTestSupport s;
    private EmulatorProbe emulator;

    @BeforeEach
    void setUp() {
        s = new DispatchTestSupport();
        emulator = EmulatorProbe.get();
        setFaults("unavailable", false);
    }

    private void setFaults(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unavailable", false);
        m.put("executionDelayMs", 0);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        assertThat(emulator.setFaults(m).status()).isEqualTo(200);
    }

    private long attempts(UUID id) {
        return s.system.appCount("select count(*) from dispatch_attempt where task_id = ?", id);
    }

    @Test
    void attentionIsRaisedAfterTheThresholdAndTheRetriesNeverStop() {
        setFaults("unavailable", true);
        UUID id = s.createTask();
        s.dispatcher.runOnce();

        for (int minutes = 5; minutes < 15; minutes += 5) {
            s.system.clock.advance(Duration.ofMinutes(5));
            s.dispatcher.runOnce();
            assertThat(s.task(id).attentionRequired()).as("after %d min: below the threshold", minutes).isFalse();
        }
        s.system.clock.advance(Duration.ofMinutes(5)); // 15 min since the first attempt
        s.dispatcher.runOnce();

        assertThat(s.task(id).attentionRequired()).isTrue();
        assertThat(s.task(id).attentionSince()).isEqualTo(dev.exchangehub.app.support.TestSystem.START);
        for (int i = 0; i < 30; i++) {
            s.system.clock.advance(Duration.ofMinutes(5));
            s.dispatcher.runOnce();
        }
        assertThat(attempts(id)).as("no attempt limit").isGreaterThan(30);
        assertThat(s.task(id).state()).isEqualTo(TaskState.PENDING_DISPATCH);
        assertThat(s.outbox("task_id = ? and state = 'PENDING'", id)).as("the next attempt is still planned").isEqualTo(1);
    }

    @Test
    void attentionIsClearedWhenTheTaskIsFinallyAccepted() {
        setFaults("unavailable", true);
        UUID id = s.createTask();
        s.dispatcher.runOnce();
        s.system.clock.advance(Duration.ofMinutes(16));
        s.dispatcher.runOnce();
        assertThat(s.task(id).attentionRequired()).isTrue();

        setFaults("unavailable", false);
        s.system.clock.advance(Duration.ofMinutes(6));
        s.dispatcher.runOnce();

        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
        assertThat(s.task(id).attentionRequired()).isFalse();
    }

    @Test
    void aContentRejectionIsPermanentAndNeverRetried() {
        UUID id = UUID.randomUUID();
        NewTask n = s.newTask(id);
        s.machine.create(new NewTask(n.id(), n.initiatorId(), n.initiatorName(), n.idempotencyKey(), n.contentHash(),
                n.operationType(), "REJECT-1", n.amount(), n.comment())).orElseThrow();

        s.dispatcher.runOnce();
        s.system.clock.advance(Duration.ofHours(1));
        s.dispatcher.runOnce();

        assertThat(attempts(id)).isEqualTo(1);
        assertThat(s.system.appStrings("select outcome || ' ' || http_status from dispatch_attempt where task_id = '" + id + "'"))
                .containsExactly("PERMANENT_ERROR 422");
        assertThat(s.task(id).state()).isEqualTo(TaskState.REJECTED);
        assertThat(s.outbox("task_id = ? and state in ('PENDING', 'IN_FLIGHT')", id)).isZero();
        assertThat(emulator.submissions(id)).isZero();
    }

    @Test
    void aRateLimitedSubmitWaitsAtLeastRetryAfter() {
        setFaults("rateLimitNext", 1);
        UUID id = s.createTask();

        s.dispatcher.runOnce();

        assertThat(s.system.appStrings("select http_status || ' ' || outcome from dispatch_attempt where task_id = '" + id + "'"))
                .containsExactly("429 TRANSIENT_ERROR");
        s.system.clock.advance(Duration.ofSeconds(4));
        assertThat(s.dispatcher.runOnce()).as("before Retry-After (5 s)").isZero();
        s.system.clock.advance(Duration.ofSeconds(1));
        assertThat(s.dispatcher.runOnce()).isEqualTo(1);
        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
    }
}
