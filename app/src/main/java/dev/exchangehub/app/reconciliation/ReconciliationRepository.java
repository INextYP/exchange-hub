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

    /** Ends a run that is still going. @return false if it was already finished */
    boolean finishRun(UUID id, Instant at, int checked, int matched) {
        return jdbc.sql("update reconciliation_run set finished_at = :f, checked = :c, matched = :m where id = :id and finished_at is null")
                .param("f", ts(at)).param("c", checked).param("m", matched).param("id", id).update() == 1;
    }

    /** Runs without an end: going right now, or left behind by a process that died. Oldest first. */
    List<RunRow> unfinishedRuns() {
        return jdbc.sql("select id, started_at, finished_at, started_by, checked, matched from reconciliation_run where finished_at is null order by seq")
                .query(ReconciliationRepository::run).list();
    }

    /**
     * Why a finished run failed: the audit entry written in the same transaction as its end (a FAILED status needs no column). The
     * range on the indexed time keeps it cheap however long the audit is.
     */
    Optional<String> failureOf(RunRow run) {
        return jdbc.sql("""
                        select coalesce(reason, 'unknown reason') from audit_log
                        where at >= :s and action = 'RECONCILIATION_FAILED' and details->>'runId' = :id limit 1""")
                .param("s", ts(run.startedAt())).param("id", run.id().toString()).query(String.class).optional();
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

    /** "taskId|fingerprint" of every acknowledged row of the given tasks, in one query (see DiscrepancyClassifier.fingerprint). */
    java.util.Set<String> acknowledgedFingerprints(java.util.Collection<UUID> taskIds) {
        if (taskIds.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(jdbc.sql("""
                        select task_id, type, our_state, external_state, external_execution_count from reconciliation_item
                        where resolved_action = 'ACKNOWLEDGE' and task_id = any(:ids)""")
                .param("ids", taskIds.toArray(UUID[]::new))
                .query((rs, n) -> taskFingerprint(rs.getObject("task_id", UUID.class), DiscrepancyClassifier.fingerprint(rs.getString("type"),
                        rs.getString("our_state"), rs.getString("external_state"), (Integer) rs.getObject("external_execution_count"))))
                .list());
    }

    static String taskFingerprint(UUID taskId, String fingerprint) {
        return taskId + "|" + fingerprint;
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
                Arrays.stream(rs.getString("suggested_actions").split(",")).filter(a -> !a.isEmpty()).collect(Collectors.toList()),
                rs.getString("resolved_action"), rs.getString("resolved_by"), r == null ? null : r.toInstant());
    }
}
