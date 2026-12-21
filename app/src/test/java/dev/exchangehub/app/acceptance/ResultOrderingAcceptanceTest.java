package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** D04: only a greater sequence applies; duplicates and stale messages are recorded as ignored. S-D04-2..4. */
class ResultOrderingAcceptanceTest extends AcceptanceTest {

    @Test
    void sD04_2_reorderedProgressAfterResultIsIgnoredAsStale() {
        setFaults("reorderNext", 1);
        UUID id = createTask("CONTRACT-001");

        pump();

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("COMPLETED");
        List<JsonNode> inbound = list(d.at("/inboundMessages"));
        assertThat(inbound).anySatisfy(m -> {
            assertThat(m.get("sequence").asInt()).isEqualTo(1);
            assertThat(m.get("decision").asString()).isEqualTo("STALE");
            assertThat(m.get("decisionNote").asString()).isEqualTo("проигнорировано: устарело");
        });
        assertThat(inbound).anySatisfy(m -> {
            assertThat(m.get("sequence").asInt()).isEqualTo(2);
            assertThat(m.get("decision").asString()).isEqualTo("APPLIED");
        });
    }

    @Test
    void sD04_3_duplicateDeliveryIsRecordedAsDuplicate() {
        setFaults("duplicateDeliveryNext", 1);
        UUID id = createTask("CONTRACT-001");

        pump();

        JsonNode d = details(id);
        assertThat(d.at("/task/state").asString()).isEqualTo("COMPLETED");
        assertThat(list(d.at("/inboundMessages"))).anySatisfy(m -> {
            assertThat(m.get("decision").asString()).isEqualTo("DUPLICATE");
            assertThat(m.get("decisionNote").asString()).isEqualTo("проигнорировано: дубль");
        });
        assertThat(list(d.at("/audit"))).filteredOn(a -> "COMPLETED".equals(a.path("toState").asString())).hasSize(1);
    }

    @Test
    void sD04_4_staleMessageNeverRollsBackAFinalState() {
        UUID id = createTask("CONTRACT-001");
        pump();
        assertThat(state(id)).isEqualTo("COMPLETED");

        var r = postInbound(resultMessage(UUID.randomUUID(), id, 1, "PROGRESS", null), true);

        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(r.at("/status").asString()).isEqualTo("STALE");
        assertThat(state(id)).isEqualTo("COMPLETED");
    }
}
