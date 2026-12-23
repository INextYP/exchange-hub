package dev.exchangehub.app.demo;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.TestSystem;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Review PR8 #5030728518: the seed has its own copy of the content hash of the tasks module; if the two drift apart the
 * similar-task hint stops working on seeded rows without anyone noticing. The reference value is what the real service stores.
 */
@Tag("acceptance")
class SeedContentHashTest {

    private static String storedHash(String type, String reference, String amount, String comment) {
        TestSystem system = TestSystem.get();
        system.reset();
        Map<String, Object> input = new HashMap<>();
        input.put("operationType", type);
        input.put("reference", reference);
        input.put("amount", amount);
        input.put("comment", comment);
        Api.Res r = Api.as("initiator1").post("/api/tasks", input, Map.of("Idempotency-Key", UUID.randomUUID().toString()));
        assertThat(r.status()).as("%s", r).isEqualTo(201);
        return system.appStrings("select content_hash from tasks where id = '" + r.at("/task/id").asString() + "'").get(0);
    }

    @Test
    void theSeedHashEqualsTheHashTheServiceStores() {
        assertThat(SeedPlanner.hash("ISSUE_CERTIFICATE", "CERT-100001", new BigDecimal("100.00"), null))
                .isEqualTo(storedHash("ISSUE_CERTIFICATE", "CERT-100001", "100.00", null));
        assertThat(SeedPlanner.hash("UPDATE_ADDRESS", "ADDR-100002", null, "Срочно"))
                .isEqualTo(storedHash("UPDATE_ADDRESS", "ADDR-100002", null, "Срочно"));
        assertThat(SeedPlanner.hash("CLOSE_CONTRACT", "CNTR-100003", new BigDecimal("2500.50"), "По запросу клиента"))
                .isEqualTo(storedHash("CLOSE_CONTRACT", "CNTR-100003", "2500.50", "По запросу клиента"));
    }

    @Test
    void trailingZerosOfTheAmountDoNotChangeTheHash() {
        assertThat(SeedPlanner.hash("ISSUE_CERTIFICATE", "CERT-100001", new BigDecimal("100.00"), null))
                .isEqualTo(SeedPlanner.hash("ISSUE_CERTIFICATE", "CERT-100001", new BigDecimal("100"), null))
                .isEqualTo(storedHash("ISSUE_CERTIFICATE", "CERT-100001", "100", null));
    }
}
