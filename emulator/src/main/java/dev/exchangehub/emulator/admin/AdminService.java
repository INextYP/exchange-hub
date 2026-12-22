package dev.exchangehub.emulator.admin;

import dev.exchangehub.emulator.common.ApiException;
import dev.exchangehub.emulator.common.Sql;
import dev.exchangehub.emulator.delivery.OutboundMessages;
import dev.exchangehub.emulator.faults.FaultService;
import dev.exchangehub.emulator.operations.PayloadCodec;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Independent verification and fault helpers (demo / tests only). */
@Service
public class AdminService {

    public static final int MAX_SEED = 10_000;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final JsonMapper mapper;
    private final PayloadCodec codec;
    private final OutboundMessages messages;
    private final FaultService faults;

    public AdminService(JdbcClient jdbc, PlatformTransactionManager tm, Clock clock, JsonMapper mapper,
            PayloadCodec codec, OutboundMessages messages, FaultService faults) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.clock = clock;
        this.mapper = mapper;
        this.codec = codec;
        this.messages = messages;
        this.faults = faults;
    }

    /** The independent sensor (execution_log) and per-key metrics; an unknown or forgotten key answers zeros, never 404. */
    public ObjectNode executionCount(UUID key) {
        ObjectNode n = mapper.createObjectNode();
        n.put("operationKey", key.toString());
        n.put("executionCount", jdbc.sql("select count(*) from execution_log where operation_key = ?")
                .param(key).query(Long.class).single());
        n.put("submissions", jdbc.sql("select coalesce(sum(submissions), 0) from operations where operation_key = ?")
                .param(key).query(Long.class).single());
        n.put("duplicatesSuppressed", jdbc.sql("select coalesce(sum(duplicates_suppressed), 0) from operations where operation_key = ?")
                .param(key).query(Long.class).single());
        n.put("statusRequests", jdbc.sql("select coalesce(sum(status_requests), 0) from operations where operation_key = ?")
                .param(key).query(Long.class).single());
        Instant executedAt = jdbc.sql("select min(executed_at) as executed_at from execution_log where operation_key = ?").param(key)
                .query((rs, i) -> Sql.instant(rs, "executed_at")).optional().orElse(null);
        if (executedAt == null) {
            n.putNull("executedAt");
        } else {
            n.put("executedAt", executedAt.toString());
        }
        return n;
    }

    public ObjectNode stats() {
        ObjectNode n = mapper.createObjectNode();
        n.put("operations", scalar("select count(*) from operations"));
        n.put("executions", scalar("select count(*) from execution_log"));
        n.put("operationsExecutedMoreThanOnce", scalar(
                "select count(*) from (select operation_key from execution_log group by operation_key having count(*) > 1) t"));
        n.put("submissions", scalar("select coalesce(sum(submissions), 0) from operations"));
        n.put("duplicateSubmissions", scalar("select coalesce(sum(submissions - 1), 0) from operations"));
        n.put("duplicatesSuppressed", scalar("select coalesce(sum(duplicates_suppressed), 0) from operations"));
        return n;
    }

    private long scalar(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    /** A correctly signed (by the delivery worker), unparseable message labelled as JSON. */
    public void injectGarbage() {
        jdbc.sql("""
                insert into garbage_messages (id, body, state, due_at, attempts, created_at)
                values (?, ?, 'PENDING', ?, 0, ?)""")
                .param(UUID.randomUUID()).param("{\"messageId\": not-json <garbage>")
                .param(Sql.ts(clock.instant())).param(Sql.ts(clock.instant())).update();
    }

    /** Removes the operation with its queue and messages; the execution history stays. */
    public boolean forget(UUID key) {
        Boolean found = tx.execute(s -> {
            jdbc.sql("delete from operation_attempts where operation_key = ?").param(key).update();
            return jdbc.sql("delete from operations where operation_key = ?").param(key).update() > 0;
        });
        return Boolean.TRUE.equals(found);
    }

    public int seed(JsonNode body) {
        JsonNode ops = body == null ? null : body.get("operations");
        if (ops == null || !ops.isArray() || ops.size() > MAX_SEED) {
            throw ApiException.badRequest("operations must be an array of at most " + MAX_SEED + " items");
        }
        Integer created = tx.execute(s -> {
            int count = 0;
            for (JsonNode o : ops) {
                count += seedOne(o);
            }
            return count;
        });
        return created == null ? 0 : created;
    }

    private int seedOne(JsonNode o) {
        UUID key = PayloadCodec.uuid(o, "operationKey");
        JsonNode type = o.get("operationType");
        PayloadCodec.Content c = codec.parse(type == null || !type.isString() ? null : type.asString(), o.get("payload"));
        String status = o.path("status").asString("");
        if (!status.equals("RECEIVED") && !status.equals("COMPLETED") && !status.equals("FAILED")) {
            throw ApiException.badRequest("status must be RECEIVED, COMPLETED or FAILED");
        }
        Instant received = instant(o, "receivedAt", true);
        boolean executed = !status.equals("RECEIVED");
        Instant executedAt = executed ? (o.hasNonNull("executedAt") ? instant(o, "executedAt", true) : received) : null;
        String outcome = executed ? (status.equals("COMPLETED") ? "SUCCEEDED" : "FAILED") : null;
        String code = !executed ? null : o.hasNonNull("resultCode") ? o.get("resultCode").asString()
                : status.equals("FAILED") ? "AMOUNT_LIMIT_EXCEEDED" : "CERT-SEED";
        int inserted = jdbc.sql("""
                insert into operations (operation_key, operation_type, payload, payload_hash, status, received_at,
                  executed_at, submissions, next_sequence, result_outcome, result_code)
                values (?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)
                on conflict (operation_key) do nothing""")
                .param(key).param(c.type()).param(c.payload()).param(c.hash()).param(status).param(Sql.ts(received))
                .param(Sql.ts(executedAt)).param(executed ? 3 : 2)
                .param(outcome).param(code).update();
        if (inserted == 0) {
            return 0;
        }
        messages.create(key, 1, "PROGRESS", null, null, "accepted", received, received, "DELIVERED");
        if (!executed) {
            // in-flight seeded operations complete normally: queued with the current executionDelayMs
            jdbc.sql("insert into execution_queue (operation_key, due_at) values (?, ?)").param(key)
                    .param(Sql.ts(clock.instant().plusMillis(faults.get().number("executionDelayMs")))).update();
        }
        if (executed) {
            jdbc.sql("""
                    insert into executions (operation_key, executed_at, outcome, result_code) values (?, ?, ?, ?)
                    on conflict (operation_key) do nothing""")
                    .param(key).param(Sql.ts(executedAt)).param(outcome).param(code).update();
            jdbc.sql("insert into execution_log (operation_key, attempt_id, executed_at) values (?, null, ?)")
                    .param(key).param(Sql.ts(executedAt)).update();
            messages.create(key, 2, "RESULT", outcome, code, "seeded", executedAt, executedAt, "DELIVERED");
        }
        return 1;
    }

    private static Instant instant(JsonNode o, String field, boolean required) {
        JsonNode v = o.get(field);
        if (v == null || v.isNull()) {
            if (required) {
                throw ApiException.badRequest(field + " is required");
            }
            return null;
        }
        try {
            return Instant.parse(v.asString(""));
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest(field + " must be an ISO-8601 instant");
        }
    }
}
