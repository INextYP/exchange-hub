package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.dispatch.AttemptSummary;
import dev.exchangehub.app.dispatch.DispatchHistory;
import dev.exchangehub.app.inbound.Quarantine;
import dev.exchangehub.app.tasks.ProblemKind;
import dev.exchangehub.app.tasks.TaskQueries;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/operator/queue}: tasks that need a person, oldest problem first, with the count of unreviewed quarantined messages (spec §10.1). */
@RestController
class ProblemQueueController {

    private final TaskQueries queries;
    private final TaskCard card;
    private final DispatchHistory history;
    private final Quarantine quarantine;
    private final Clock clock;

    ProblemQueueController(TaskQueries queries, TaskCard card, DispatchHistory history, Quarantine quarantine, Clock clock) {
        this.queries = queries;
        this.card = card;
        this.history = history;
        this.quarantine = quarantine;
        this.clock = clock;
    }

    @GetMapping("/api/operator/queue")
    Map<String, Object> queue(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                              @RequestParam(required = false) String problem) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.malformed("invalid paging");
        }
        ProblemKind kind = null;
        if (problem != null && !problem.isBlank()) {
            try {
                kind = ProblemKind.valueOf(problem);
            } catch (IllegalArgumentException e) {
                throw ApiException.malformed("unknown problem kind");
            }
        }
        TaskQueries.ProblemPage p = queries.problems(kind, clock.instant(), history.resultTimeout(), page, size);
        List<Map<String, Object>> items = new ArrayList<>();
        var summaries = history.attemptSummaries(p.items().stream().map(i -> i.task().id()).toList());
        for (TaskQueries.ProblemItem i : p.items()) {
            AttemptSummary attempts = summaries.get(i.task().id());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("task", card.view(i.task()));
            m.put("problems", i.problems());
            m.put("since", i.since());
            m.put("attempts", attempts == null ? 0 : attempts.count());
            m.put("lastError", attempts == null ? null : attempts.lastError());
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("page", p.page());
        out.put("size", p.size());
        out.put("totalElements", p.totalElements());
        out.put("quarantineOpen", quarantine.openCount());
        return out;
    }
}
