package dev.exchangehub.app.reconciliation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL of the reconciliation tables. */
@Repository
class ReconciliationRepository {

    record ItemRow(UUID id, UUID runId, UUID taskId, String type, String ourState, String externalState, Integer externalExecutionCount,
                   long taskVersion, List<String> suggestedActions, String resolvedAction, String resolvedBy, Instant resolvedAt) {
        boolean resolved() {
            return resolvedAction != null;
        }
    }

    record RunRow(UUID id, Instant startedAt, Instant finishedAt, String startedBy, int checked, int matched) { }

    private static final String ITEM = """
            select id, run_id, task_id, type, our_state, external_state, external_execution_count, task_version,
                   suggested_actions, resolved_action, resolved_by, resolved_at from reconciliation_item""";

    private final JdbcClient jdbc;

    ReconciliationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime ts(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    void insertRun(UUID id, Instant startedAt, Instant finishedAt, String by, int checked, int matched) {
        jdbc.sql("insert into reconciliation_run (id, started_at, finished_at, started_by, checked, matched) values (:id, :s, :f, :by, :c, :m)")
                .param("id", id).param("s", ts(startedAt)).param("f", ts(finishedAt)).param("by", by).param("c", checked).param("m", matched).update();
    }

    void insertItem(ItemRow i) {
        jdbc.sql("""
                        insert into reconciliation_item (id, run_id, task_id, type, our_state, external_state, external_execution_count,
                                                         task_version, suggested_actions)
                        values (:id, :run, :task, :type, :our, :ext, :cnt, :ver, :actions)""")
                .param("id", i.id()).param("run", i.runId()).param("task", i.taskId()).param("type", i.type()).param("our", i.ourState())
                .param("ext", i.externalState()).param("cnt", i.externalExecutionCount()).param("ver", i.taskVersion())
                .param("actions", String.join(",", i.suggestedActions())).update();
    }

    Optional<RunRow> latestRun() {
        return jdbc.sql("select id, started_at, finished_at, started_by, checked, matched from reconciliation_run order by seq desc limit 1")
                .query(ReconciliationRepository::run).optional();
    }

    List<ItemRow> items(UUID runId) {
        return jdbc.sql(ITEM + " i where i.run_id = :r order by (select created_at from tasks t where t.id = i.task_id), i.id")
                .param("r", runId).query(ReconciliationRepository::item).list();
    }

    Optional<ItemRow> findItem(UUID id) {
        return jdbc.sql(ITEM + " where id = :id").param("id", id).query(ReconciliationRepository::item).optional();
    }

    /** True when an operator already acknowledged this kind of difference for the task: it is not offered again. */
    boolean acknowledged(UUID taskId, String type) {
        return jdbc.sql("select count(*) from reconciliation_item where task_id = :t and type = :ty and resolved_action = 'ACKNOWLEDGE'")
                .param("t", taskId).param("ty", type).query(Long.class).single() > 0;
    }

    /** Resolves the item only if nobody did before. @return false if it was already resolved */
    boolean resolve(UUID id, String action, String by, Instant at, String comment) {
        return jdbc.sql("""
                        update reconciliation_item set resolved_action = :a, resolved_by = :by, resolved_at = :at, comment = :c
                        where id = :id and resolved_action is null""")
                .param("a", action).param("by", by).param("at", ts(at)).param("c", comment).param("id", id).update() == 1;
    }

    private static RunRow run(ResultSet rs, int n) throws SQLException {
        OffsetDateTime f = rs.getObject("finished_at", OffsetDateTime.class);
        return new RunRow(rs.getObject("id", UUID.class), rs.getObject("started_at", OffsetDateTime.class).toInstant(),
                f == null ? null : f.toInstant(), rs.getString("started_by"), rs.getInt("checked"), rs.getInt("matched"));
    }

    private static ItemRow item(ResultSet rs, int n) throws SQLException {
        OffsetDateTime r = rs.getObject("resolved_at", OffsetDateTime.class);
        return new ItemRow(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class), rs.getObject("task_id", UUID.class),
                rs.getString("type"), rs.getString("our_state"), rs.getString("external_state"),
                (Integer) rs.getObject("external_execution_count"), rs.getLong("task_version"),
                Arrays.stream(rs.getString("suggested_actions").split(",")).collect(Collectors.toList()),
                rs.getString("resolved_action"), rs.getString("resolved_by"), r == null ? null : r.toInstant());
    }
}
