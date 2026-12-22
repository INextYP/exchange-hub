package dev.exchangehub.app.audit.internal;

import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.audit.AuditPageResult;
import dev.exchangehub.app.common.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/audit} — SUPERVISOR only (role rule lives in the identity security configuration). */
@RestController
@RequestMapping("/api/audit")
class AuditController {

    private final AuditLog audit;

    AuditController(AuditLog audit) {
        this.audit = audit;
    }

    @GetMapping
    AuditPageResult list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                         @RequestParam(required = false) UUID taskId, @RequestParam(required = false) String actor,
                         @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.malformed("page must be >= 0 and size within 1..100");
        }
        return audit.query(taskId, actor, from, to, page, size);
    }
}
