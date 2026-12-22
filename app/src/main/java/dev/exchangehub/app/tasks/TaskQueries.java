package dev.exchangehub.app.tasks;

import dev.exchangehub.app.tasks.internal.TaskRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read models over the {@code tasks} table for the operator and the supervisor: the problem queue and the completion report. */
@Service
public class TaskQueries {

    public record ProblemItem(Task task, List<ProblemKind> problems, Instant since) { }

    public record ProblemPage(List<ProblemItem> items, int page, int size, long totalElements) { }

    public record ReportItem(UUID taskId, OperationType operationType, String reference, String initiator, Instant completedAt,
                             String resultCode, boolean confirmedAfterManualClose) { }

    /**
     * Only real results count (D02): {@code completedTotal} is COMPLETED with a received SUCCEEDED result. A task closed by hand
     * is never in it, whether or not the external system answered later; those are shown in the two separate counters.
     * "Accepted by the external system" ({@code ACCEPTED}) is not a result and appears nowhere here.
     */
    public record CompletionReport(Instant from, Instant to, long completedTotal, Map<String, Long> byOperationType,
                                   long closedManuallyUnconfirmed, long closedManuallyAwaitingResolution, List<ReportItem> items,
                                   boolean itemsTruncated) { }

    static final int REPORT_ITEMS = 500;

    private final JdbcClient jdbc;

    TaskQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime ts(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    /** Oldest problem first. {@code kind == null}: any problem. */
    @Transactional(readOnly = true)
    public ProblemPage problems(ProblemKind kind, Instant now, Duration resultTimeout, int page, int size) {
        List<ProblemKind> kinds = kind == null ? List.of(ProblemKind.values()) : List.of(kind);
        StringBuilder cond = new StringBuilder();
        StringBuilder since = new StringBuilder();
        for (ProblemKind k : kinds) {
            cond.append(cond.isEmpty() ? "" : " or ").append('(').append(k.condition()).append(')');
            since.append(since.isEmpty() ? "" : ", ").append("case when ").append(k.condition()).append(" then ").append(k.since()).append(" end");
        }
        String from = "from tasks t join users u on u.id = t.initiator_id where " + cond;
        long total = jdbc.sql("select count(*) " + from).param("now", ts(now)).param("timeoutSecs", (double) resultTimeout.toSeconds())
                .query(Long.class).single();
        record Row(Task task, Instant since) { }
        List<Row> rows = jdbc.sql("select t.*, u.username as initiator_name, least(" + since + ") as problem_since " + from
                        + " order by problem_since, t.id limit :n offset :o")
                .param("now", ts(now)).param("timeoutSecs", (double) resultTimeout.toSeconds()).param("n", size).param("o", (long) page * size)
                .query((rs, i) -> new Row(TaskRepository.map(rs, i), rs.getObject("problem_since", OffsetDateTime.class).toInstant())).list();
        List<ProblemItem> items = new ArrayList<>();
        for (Row r : rows) {
            List<ProblemKind> found = new ArrayList<>();
            for (ProblemKind k : ProblemKind.values()) {
                if (k.matches(r.task(), now, resultTimeout)) {
                    found.add(k);
                }
            }
            items.add(new ProblemItem(r.task(), found, r.since()));
        }
        return new ProblemPage(items, page, size, total);
    }

    /** The period is half-open, [from, to): reports back to back never count a task twice. Items: the newest {@value #REPORT_ITEMS}, oldest first within them; {@code itemsTruncated} says that older ones were left out (the totals are complete). COMPLETED is dated by {@code completed_at} (the time the result was received), closed tasks by {@code closed_at}. */
    @Transactional(readOnly = true)
    public CompletionReport completion(Instant from, Instant to) {
        String completed = "t.state = 'COMPLETED' and t.result_outcome = 'SUCCEEDED' and t.completed_at >= :from and t.completed_at < :to";
        Map<String, Long> byType = new java.util.LinkedHashMap<>();
        long total = 0;
        for (var e : jdbc.sql("select t.operation_type, count(*) as n from tasks t where " + completed + " group by t.operation_type order by 1")
                .param("from", ts(from)).param("to", ts(to)).query((rs, i) -> Map.entry(rs.getString(1), rs.getLong(2))).list()) {
            byType.put(e.getKey(), e.getValue());
            total += e.getValue();
        }
        List<ReportItem> items = jdbc.sql("select t.*, u.username as initiator_name from tasks t join users u on u.id = t.initiator_id where "
                        + completed + " order by t.completed_at desc, t.id desc limit " + (REPORT_ITEMS + 1))
                .param("from", ts(from)).param("to", ts(to))
                .query((rs, i) -> TaskRepository.map(rs, i)).list().stream()
                .map(t -> new ReportItem(t.id(), t.operationType(), t.reference(), t.initiator(), t.completedAt(), t.resultCode(),
                        t.confirmedAfterManualClose())).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        boolean truncated = items.size() > REPORT_ITEMS;
        items = new ArrayList<>(items.subList(0, Math.min(items.size(), REPORT_ITEMS)));
        java.util.Collections.reverse(items);
        String closed = "t.state = 'CLOSED_MANUALLY' and t.closed_at >= :from and t.closed_at < :to and ";
        long awaiting = jdbc.sql("select count(*) from tasks t where " + closed + "t.discrepancy and t.external_result_outcome is not null")
                .param("from", ts(from)).param("to", ts(to)).query(Long.class).single();
        long unconfirmed = jdbc.sql("select count(*) from tasks t where " + closed + "not (t.discrepancy and t.external_result_outcome is not null)")
                .param("from", ts(from)).param("to", ts(to)).query(Long.class).single();
        return new CompletionReport(from, to, total, byType, unconfirmed, awaiting, items, truncated);
    }
}
