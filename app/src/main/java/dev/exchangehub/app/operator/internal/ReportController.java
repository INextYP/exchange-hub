package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.tasks.TaskQueries;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/reports/completion} (SUPERVISOR): only results that were actually received (D02). */
@RestController
class ReportController {

    private final TaskQueries queries;

    ReportController(TaskQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/api/reports/completion")
    TaskQueries.CompletionReport completion(@RequestParam Instant from, @RequestParam Instant to) {
        if (from.isAfter(to)) {
            throw ApiException.malformed("from must not be after to");
        }
        return queries.completion(from, to);
    }
}
