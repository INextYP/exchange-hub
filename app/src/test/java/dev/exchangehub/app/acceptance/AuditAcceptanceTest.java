package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.support.Api;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Traceability: append-only audit with actor, transition and reason. S-AUD-1. */
class AuditAcceptanceTest extends AcceptanceTest {

    @Test
    void sAud1_transitionsAreAuditedWithActorStatesAndReason() {
        setFaults("unavailable", true);
        UUID id = createTask("CONTRACT-001");
        pump();
        long version = details(id).at("/task/version").asLong();
        Api.as("operator1").post("/api/operator/tasks/" + id + "/close",
                Map.of("expectedVersion", version, "reason", "Причина для аудита"));

        Api.Res r = Api.as("supervisor1").get("/api/audit?taskId=" + id);

        assertThat(r.status()).as("%s", r).isEqualTo(200);
        List<JsonNode> entries = list(r.at("/items"));
        assertThat(entries).anySatisfy(e -> {
            assertThat(e.get("actor").asString()).isEqualTo("initiator1");
            assertThat(e.get("toState").asString()).isEqualTo("PENDING_DISPATCH");
        });
        assertThat(entries).anySatisfy(e -> {
            assertThat(e.get("actor").asString()).isEqualTo("operator1");
            assertThat(e.get("fromState").asString()).isEqualTo("PENDING_DISPATCH");
            assertThat(e.get("toState").asString()).isEqualTo("CLOSED_MANUALLY");
            assertThat(e.get("reason").asString()).isEqualTo("Причина для аудита");
        });
    }

    @Test
    void sAud2_auditLogIsAppendOnlyAtDatabaseLevel() {
        system.appExecute("insert into audit_log (at, actor, action) values (now(), 'test', 'TEST')");

        assertThatThrownBy(() -> system.appExecute("update audit_log set actor = 'x'")).hasMessageContaining("append-only");
        assertThatThrownBy(() -> system.appExecute("delete from audit_log")).hasMessageContaining("append-only");
    }
}
