package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.inbound.Quarantine;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /api/operator/quarantine}: review of inbound messages that could not be applied. */
@RestController
@RequestMapping("/api/operator/quarantine")
class QuarantineController {

    private final Quarantine quarantine;

    QuarantineController(Quarantine quarantine) {
        this.quarantine = quarantine;
    }

    @GetMapping
    Quarantine.Page list(@RequestParam(defaultValue = "false") boolean resolved, @RequestParam(defaultValue = "0") int page,
                         @RequestParam(defaultValue = "20") int size) {
        return quarantine.page(resolved, Math.max(page, 0), Math.min(Math.max(size, 1), 100));
    }

    @PostMapping("/{id}/resolve")
    Quarantine.Item resolve(Authentication auth, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        Object comment = body.get("comment");
        return quarantine.resolve(id, CurrentUser.of(auth).username(), comment instanceof String s ? s : null);
    }

    @PostMapping("/{id}/reprocess")
    Quarantine.Reprocessed reprocess(Authentication auth, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        Object comment = body.get("comment");
        return quarantine.reprocess(id, CurrentUser.of(auth).username(), comment instanceof String s ? s : null);
    }
}
