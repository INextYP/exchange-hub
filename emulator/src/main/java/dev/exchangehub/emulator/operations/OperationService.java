package dev.exchangehub.emulator.operations;

import dev.exchangehub.emulator.common.ApiException;
import dev.exchangehub.emulator.common.Dedup;
import dev.exchangehub.emulator.common.OperationMetrics;
import dev.exchangehub.emulator.common.Sql;
import dev.exchangehub.emulator.delivery.OutboundMessages;
import dev.exchangehub.emulator.execution.ExecutionService;
import dev.exchangehub.emulator.faults.Counter;
import dev.exchangehub.emulator.faults.FaultService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The operations API: submit, status, batch status (spec 6.1, 6.3). */
@Service
public class OperationService {

    public static final int MAX_BATCH = 500;

    public record Answer(int status, ObjectNode body) { }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final JsonMapper mapper;
    private final PayloadCodec codec;
    private final FaultService faults;
    private final ExecutionService executions;
    private final OutboundMessages messages;
    private final Dedup dedup;
    private final OperationMetrics metrics;

    public OperationService(JdbcClient jdbc, PlatformTransactionManager tm, Clock clock, JsonMapper mapper,
            PayloadCodec codec, FaultService faults, ExecutionService executions, OutboundMessages messages,
            Dedup dedup, OperationMetrics metrics) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.clock = clock;
        this.mapper = mapper;
        this.codec = codec;
        this.faults = faults;
        this.executions = executions;
        this.messages = messages;
        this.dedup = dedup;
        this.metrics = metrics;
    }

    /** 503 while unavailable; 429 with Retry-After: 5 for the next N requests. Nothing is processed then. */
    private void gate() {
        if (faults.get().unavailable()) {
            throw new ApiException(503, "SERVICE_UNAVAILABLE", "emulator is unavailable (fault)");
        }
        if (faults.consume(Counter.RATE_LIMIT)) {
            throw new ApiException(429, "RATE_LIMITED", "too many requests (fault)", Map.of("Retry-After", "5"));
        }
    }

    // ---- submit -----------------------------------------------------------------------------------------

    public Answer submit(String attemptHeader, String rawBody) {
        gate();
        JsonNode body;
        try {
            body = mapper.readTree(rawBody);
        } catch (RuntimeException e) {
            throw ApiException.badRequest("request body is not valid JSON");
        }
        if (body == null || !body.isObject()) {
            throw ApiException.badRequest("request body must be a JSON object");
        }
        if (attemptHeader == null) {
            throw ApiException.badRequest("X-Attempt-Id header is required");
        }
        UUID headerAttempt = PayloadCodec.parseUuid(attemptHeader, "X-Attempt-Id");
        UUID key = PayloadCodec.uuid(body, "operationKey");
        UUID attemptId = PayloadCodec.uuid(body, "attemptId");
        if (!headerAttempt.equals(attemptId)) {
            throw ApiException.badRequest("attemptId must equal X-Attempt-Id");
        }
        JsonNode type = body.get("operationType");
        PayloadCodec.Content content = codec.parse(type == null || !type.isString() ? null : type.asString(), body.get("payload"));

        if (content.reference().startsWith("REJECT") || faults.consume(Counter.REJECT_CONTENT)) {
            throw new ApiException(422, "CONTENT_REJECTED", "content rejected");
        }

        Answer answer = tx.execute(s -> store(key, attemptId, content));
        if (faults.consume(Counter.LOSE_RESPONSE)) {
            executions.executeNow(key);
            sleep(faults.get().number("loseResponseDelayMs"));
        }
        return answer;
    }

    private Answer store(UUID key, UUID attemptId, PayloadCodec.Content c) {
        Instant now = clock.instant();
        long delay = faults.get().number("executionDelayMs");
        int inserted = jdbc.sql("""
                insert into operations (operation_key, operation_type, payload, payload_hash, status, received_at, submissions, next_sequence)
                values (?, ?, ?, ?, 'RECEIVED', ?, 1, 2)
                on conflict (operation_key) do nothing""")
                .param(key).param(c.type()).param(c.payload()).param(c.hash()).param(Sql.ts(now)).update();
        if (inserted == 1) {
            recordAttempt(key, attemptId, "SUBMIT", now);
            jdbc.sql("insert into execution_queue (operation_key, due_at) values (?, ?)")
                    .param(key).param(Sql.ts(now.plusMillis(delay))).update();
            // reorder fault: decided now, PROGRESS is held until RESULT exists (see ExecutionService)
            boolean hold = faults.consume(Counter.REORDER);
            messages.create(key, 1, "PROGRESS", null, null, "accepted", now, now, hold ? "HELD" : "PENDING");
            return submitAnswer(202, key, attemptId, "RECEIVED", false, now);
        }
        Optional<Object[]> same = jdbc.sql("""
                update operations set submissions = submissions + 1
                where operation_key = ? and payload_hash = ? returning status, received_at""")
                .param(key).param(c.hash())
                .query((rs, i) -> new Object[] {rs.getString(1), Sql.instant(rs, "received_at")}).optional();
        recordAttempt(key, attemptId, "SUBMIT", now);
        if (same.isEmpty()) {
            throw new ApiException(409, "OPERATION_KEY_CONFLICT", "operationKey already used with a different payload");
        }
        if (dedup.enabled()) {
            metrics.duplicateSuppressed(key); // answered without executing: the repeat arrived and was cut off
        } else {
            // test-only mode without the guard: the repeat is executed again
            jdbc.sql("insert into execution_queue (operation_key, due_at) values (?, ?) on conflict do nothing")
                    .param(key).param(Sql.ts(now.plusMillis(delay))).update();
        }
        return submitAnswer(200, key, attemptId, (String) same.get()[0], true, (Instant) same.get()[1]);
    }

    private Answer submitAnswer(int status, UUID key, UUID attemptId, String state, boolean duplicate, Instant receivedAt) {
        ObjectNode n = mapper.createObjectNode();
        n.put("operationKey", key.toString());
        n.put("attemptId", attemptId.toString());
        n.put("status", state);
        n.put("duplicate", duplicate);
        n.put("receivedAt", receivedAt.toString());
        return new Answer(status, n);
    }

    private void recordAttempt(UUID key, UUID attemptId, String kind, Instant now) {
        jdbc.sql("insert into operation_attempts (operation_key, attempt_id, kind, at) values (?, ?, ?, ?)")
                .param(key).param(attemptId).param(kind).param(Sql.ts(now)).update();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms); // real-time wait on purpose: the answer must outlive the client's read timeout
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- status -----------------------------------------------------------------------------------------

    public ObjectNode status(String attemptHeader, String keyText) {
        gate();
        UUID key = PayloadCodec.parseUuid(keyText, "operationKey");
        UUID attempt = requireAttempt(attemptHeader);
        ObjectNode n = tx.execute(s -> {
            if (!exists(key)) {
                return null;
            }
            recordAttempt(key, attempt, "STATUS", clock.instant());
            metrics.statusRequest(key);
            return statusOf(key);
        });
        if (n == null) {
            throw new ApiException(404, "OPERATION_NOT_FOUND", "operation is unknown");
        }
        return n;
    }

    public ObjectNode statusBatch(String attemptHeader, String rawBody) {
        gate();
        UUID attempt = requireAttempt(attemptHeader);
        JsonNode body;
        try {
            body = mapper.readTree(rawBody);
        } catch (RuntimeException e) {
            throw ApiException.badRequest("request body is not valid JSON");
        }
        JsonNode keysNode = body == null ? null : body.get("operationKeys");
        if (keysNode == null || !keysNode.isArray()) {
            throw ApiException.badRequest("operationKeys must be an array");
        }
        if (keysNode.size() > MAX_BATCH) {
            throw ApiException.badRequest("at most " + MAX_BATCH + " operationKeys per request");
        }
        Set<UUID> keys = new LinkedHashSet<>();
        for (JsonNode k : keysNode) {
            keys.add(PayloadCodec.parseUuid(k.asString(""), "operationKeys[]"));
        }
        return tx.execute(s -> {
            ObjectNode out = mapper.createObjectNode();
            ArrayNode known = out.putArray("operations");
            ArrayNode unknown = out.putArray("unknown");
            Instant now = clock.instant();
            for (UUID key : keys) {
                if (exists(key)) {
                    recordAttempt(key, attempt, "STATUS_BATCH", now);
                    metrics.statusRequest(key);
                    known.add(statusOf(key));
                } else {
                    unknown.add(key.toString());
                }
            }
            return out;
        });
    }

    private static UUID requireAttempt(String header) {
        if (header == null) {
            throw ApiException.badRequest("X-Attempt-Id header is required");
        }
        return PayloadCodec.parseUuid(header, "X-Attempt-Id");
    }

    private boolean exists(UUID key) {
        return jdbc.sql("select count(*) from operations where operation_key = ?").param(key).query(Long.class).single() > 0;
    }

    private ObjectNode statusOf(UUID key) {
        ObjectNode n = mapper.createObjectNode();
        jdbc.sql("select status, submissions, received_at, executed_at from operations where operation_key = ?")
                .param(key).query((rs, i) -> {
                    n.put("operationKey", key.toString());
                    n.put("status", rs.getString("status"));
                    n.put("submissions", rs.getInt("submissions"));
                    n.put("receivedAt", Sql.instant(rs, "received_at").toString());
                    Instant executed = Sql.instant(rs, "executed_at");
                    if (executed == null) {
                        n.putNull("executedAt");
                    } else {
                        n.put("executedAt", executed.toString());
                    }
                    return Boolean.TRUE;
                }).single();
        n.put("executionCount", jdbc.sql("select count(*) from execution_log where operation_key = ?")
                .param(key).query(Long.class).single());
        ArrayNode attempts = n.putArray("attemptIds");
        List<String> ids = new ArrayList<>(jdbc.sql("select attempt_id from operation_attempts where operation_key = ? order by id")
                .param(key).query((rs, i) -> rs.getString(1)).list());
        ids.forEach(attempts::add);
        Optional<String> latest = jdbc.sql("""
                select body from outbound_messages where operation_key = ? order by sequence desc limit 1""")
                .param(key).query(String.class).optional();
        if (latest.isPresent()) {
            n.set("latestResult", mapper.readTree(latest.get()));
        } else {
            n.putNull("latestResult");
        }
        return n;
    }

}
