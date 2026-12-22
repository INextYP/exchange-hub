package dev.exchangehub.app.tasks;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.TestSystem;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** D02, D06, spec §10.1: the report counts only received results, the queue lists what needs a person. Real PostgreSQL, real beans. */
class TaskQueriesTest {

    private static final Duration TIMEOUT = Duration.ofMinutes(10);
    private static final Instant FROM = TestSystem.START.minus(Duration.ofDays(1));
    private static final Instant TO = TestSystem.START.plus(Duration.ofDays(1));

    private TasksTestSupport s;
    private TaskQueries queries;

    @BeforeEach
    void setUp() {
        s = new TasksTestSupport();
        queries = s.system.app().getBean(TaskQueries.class);
    }

    private void accept(UUID id) {
        s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));
    }

    @Test
    void reportCountsOnlyReceivedResultsNotAcceptanceNotManualClose() {
        UUID accepted = s.newTask();
        accept(accepted);
        UUID completed = s.newTask();
        s.messages.apply(s.result(completed, 2, ResultOutcome.SUCCEEDED));
        UUID failed = s.newTask();
        s.messages.apply(s.result(failed, 2, ResultOutcome.FAILED));
        UUID closed = s.newTask();
        s.machine.fire(closed, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("closed for the test"));

        TaskQueries.CompletionReport r = queries.completion(FROM, TO);

        assertThat(r.completedTotal()).isEqualTo(1);
        assertThat(r.items()).extracting(TaskQueries.ReportItem::taskId).containsExactly(completed);
        assertThat(r.byOperationType()).containsEntry("ISSUE_CERTIFICATE", 1L);
        assertThat(r.closedManuallyUnconfirmed()).isEqualTo(1);
        assertThat(r.closedManuallyAwaitingResolution()).isZero();
    }

    @Test
    void aResultThatArrivedAfterTheCloseIsAwaitingResolutionAndEntersTheReportOnlyWhenAccepted() {
        UUID id = s.newTask();
        accept(id);
        s.machine.fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("closed for the test"));
        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        TaskQueries.CompletionReport before = queries.completion(FROM, TO);
        assertThat(before.completedTotal()).isZero();
        assertThat(before.closedManuallyAwaitingResolution()).isEqualTo(1);
        assertThat(before.closedManuallyUnconfirmed()).isZero();

        s.machine.fire(id, TaskTransition.EXTERNAL_RESULT_ACCEPTED, TransitionRequest.by("operator1").reason("accepted in the test"));

        TaskQueries.CompletionReport after = queries.completion(FROM, TO);
        assertThat(after.completedTotal()).isEqualTo(1);
        assertThat(after.items().getFirst().confirmedAfterManualClose()).isTrue();
        assertThat(after.closedManuallyAwaitingResolution()).isZero();
    }

    @Test
    void reportRespectsThePeriod() {
        UUID id = s.newTask();
        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        assertThat(queries.completion(TO, TO.plus(Duration.ofDays(1))).completedTotal()).isZero();
    }

    @Test
    void queueListsOnlyTasksThatNeedAPersonAndFindsTheOverdueOnesByTheClock() {
        UUID accepted = s.newTask();
        accept(accepted);
        UUID rejected = s.newTask();
        s.messages.apply(s.result(rejected, 2, ResultOutcome.FAILED));
        UUID closed = s.newTask();
        s.machine.fire(closed, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("closed for the test"));
        UUID completed = s.newTask();
        s.messages.apply(s.result(completed, 2, ResultOutcome.SUCCEEDED));
        Instant now = TestSystem.START;

        TaskQueries.ProblemPage soon = queries.problems(null, now, TIMEOUT, 0, 50);
        assertThat(soon.items()).extracting(i -> i.task().id()).containsExactlyInAnyOrder(rejected, closed);
        assertThat(soon.totalElements()).isEqualTo(2);

        TaskQueries.ProblemPage late = queries.problems(null, now.plus(TIMEOUT), TIMEOUT, 0, 50);
        assertThat(late.items()).extracting(i -> i.task().id()).contains(accepted);
        assertThat(late.items().stream().filter(i -> i.task().id().equals(accepted)).findFirst().orElseThrow().problems())
                .containsExactly(ProblemKind.RESULT_OVERDUE);
        assertThat(queries.problems(ProblemKind.CLOSED_UNVERIFIED, now, TIMEOUT, 0, 50).items())
                .extracting(i -> i.task().id()).containsExactly(closed);

        s.machine.fire(rejected, TaskTransition.REJECTION_ACKNOWLEDGED_BY_OPERATOR, TransitionRequest.by("operator1").reason("reviewed in the test"));
        assertThat(queries.problems(ProblemKind.REJECTED, now, TIMEOUT, 0, 50).items()).isEmpty();
    }

    @Test
    void thePeriodIsHalfOpenSoBackToBackReportsNeverCountATaskTwice() {
        UUID id = s.newTask();
        Instant at = s.system.clock.instant();
        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        assertThat(queries.completion(at.minus(Duration.ofDays(1)), at).completedTotal()).as("exactly at to: excluded").isZero();
        assertThat(queries.completion(at, at.plus(Duration.ofDays(1))).completedTotal()).as("exactly at from: included").isEqualTo(1);
        assertThat(queries.completion(at, at.plus(Duration.ofDays(1))).items()).extracting(TaskQueries.ReportItem::taskId).containsExactly(id);
    }

    @Test
    void moreThanTheLimitKeepsTheNewestItemsAndSaysSo() {
        int n = TaskQueries.REPORT_ITEMS + 1;
        java.util.List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            UUID id = s.newTask();
            s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));
            ids.add(id);
            s.system.clock.advance(Duration.ofSeconds(1));
        }

        TaskQueries.CompletionReport r = queries.completion(FROM, TO);

        assertThat(r.completedTotal()).as("the totals are complete").isEqualTo(n);
        assertThat(r.itemsTruncated()).isTrue();
        assertThat(r.items()).hasSize(TaskQueries.REPORT_ITEMS);
        assertThat(r.items()).extracting(TaskQueries.ReportItem::taskId).as("the newest, oldest first")
                .containsExactlyElementsOf(ids.subList(1, n));
        assertThat(queries.completion(FROM, TO.minus(Duration.ofDays(1)).plusSeconds(10)).itemsTruncated()).isFalse();
    }
}
