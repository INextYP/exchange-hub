package dev.exchangehub.app.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.support.TestSystem;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/** The audit entry belongs to the caller's transaction; the table is append-only (spec §9). */
class AuditLogTest {

    private TestSystem system;
    private AuditLog audit;

    @BeforeEach
    void setUp() {
        system = TestSystem.get();
        system.reset();
        audit = system.app().getBean(AuditLog.class);
    }

    @Test
    void recordsEntryWithJsonDetailsAndTimeFromTheClock() {
        UUID task = UUID.randomUUID();
        audit.record(AuditEntry.of("system:dispatcher", "SOMETHING").withTask(task).withStates("A", "B").withReason("why")
                .withDetails(Map.of("k", "v", "n", 3)));

        assertThat(system.appCount("select count(*) from audit_log where task_id = ? and details ->> 'k' = 'v' and (details ->> 'n')::int = 3", task)).isEqualTo(1);
        AuditRecord r = audit.forTask(task).getFirst();
        assertThat(r.at()).isEqualTo(TestSystem.START);
        assertThat(r.actor()).isEqualTo("system:dispatcher");
        assertThat(r.fromState()).isEqualTo("A");
        assertThat(r.toState()).isEqualTo("B");
        assertThat(r.reason()).isEqualTo("why");
    }

    @Test
    void entryIsRolledBackTogetherWithTheCallersTransaction() {
        TransactionTemplate tx = new TransactionTemplate(system.app().getBean(org.springframework.transaction.PlatformTransactionManager.class));

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            audit.record(AuditEntry.of("someone", "WILL_ROLL_BACK"));
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(system.appCount("select count(*) from audit_log where action = 'WILL_ROLL_BACK'")).isZero();
    }

    @Test
    void rowsCannotBeChangedOrDeleted() {
        audit.record(AuditEntry.of("someone", "KEEP_ME"));

        assertThatThrownBy(() -> system.appExecute("update audit_log set actor = 'x'")).hasMessageContaining("append-only");
        assertThatThrownBy(() -> system.appExecute("delete from audit_log")).hasMessageContaining("append-only");
    }

    @Test
    void queryFiltersAndReturnsNewestFirst() {
        audit.record(AuditEntry.of("a", "ONE"));
        audit.record(AuditEntry.of("b", "TWO"));
        audit.record(AuditEntry.of("a", "THREE"));

        AuditPageResult all = audit.query(null, null, null, null, 0, 10);
        AuditPageResult onlyA = audit.query(null, "a", null, null, 0, 10);

        assertThat(all.items()).extracting(AuditRecord::action).containsExactly("THREE", "TWO", "ONE");
        assertThat(onlyA.items()).extracting(AuditRecord::action).containsExactly("THREE", "ONE");
        assertThat(onlyA.totalElements()).isEqualTo(2);
    }
}
