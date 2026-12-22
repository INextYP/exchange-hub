package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.tasks.ExternalMessage;
import dev.exchangehub.app.tasks.MessageKind;
import dev.exchangehub.app.tasks.MessageSource;
import dev.exchangehub.app.tasks.ResultOutcome;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Read-only view of the external system for other modules (reconciliation, D07): the status of operations by key, one at
 * a time or in batches of 500. Calls run outside any transaction. If the external system cannot give a definite answer
 * (no connection, timeout, 5xx, 429, a refused token, an unreadable body) the call fails with {@code 503
 * EXTERNAL_UNAVAILABLE}: a comparison with a guess would produce false discrepancies.
 */
@Service
public class ExternalStatuses {

    static final int BATCH = 500;

    /** The external side of one operation. {@code result*} describe {@code latestResult} when it is a RESULT, else are null. */
    public record Operation(UUID operationKey, State state, int executionCount, UUID resultMessageId, Integer resultSequence,
                            ResultOutcome resultOutcome, String resultCode, String resultMessage) {

        public enum State { RECEIVED, COMPLETED, FAILED }

        public boolean executed() {
            return state != State.RECEIVED;
        }

        public boolean hasResult() {
            return resultMessageId != null;
        }

        /** {@code latestResult} as a message for the single apply entry point; empty if there is none. */
        public Optional<ExternalMessage> resultMessage(String actor) {
            if (!hasResult()) {
                return Optional.empty();
            }
            return Optional.of(new ExternalMessage(resultMessageId, operationKey, resultSequence, MessageKind.RESULT, resultOutcome,
                    resultCode, resultMessage, MessageSource.STATUS_CHECK, null, actor));
        }
    }

    private final EmulatorClient client;
    private final IdGenerator ids;

    ExternalStatuses(EmulatorClient client, IdGenerator ids) {
        this.client = client;
        this.ids = ids;
    }

    /** @return the known operations by key; a key that is absent is unknown to the external system (404) */
    public Map<UUID, Operation> batch(Collection<UUID> keys) {
        Map<UUID, Operation> out = new LinkedHashMap<>();
        List<UUID> all = new ArrayList<>(keys);
        for (int from = 0; from < all.size(); from += BATCH) {
            List<UUID> part = all.subList(from, Math.min(all.size(), from + BATCH));
            CallResult.Response r = definite(client.statusBatch(part, ids.next()));
            if (r.status() != 200 || r.body() == null || !r.body().has("operations")) {
                throw unavailable("status-batch answered " + r.status());
            }
            try {
                for (JsonNode n : r.body().get("operations")) {
                    Operation op = parse(n);
                    out.put(op.operationKey(), op);
                }
            } catch (RuntimeException e) {
                throw unavailable("unreadable status-batch body");
            }
        }
        return out;
    }

    /** @return the operation, or empty on 404 (unknown to the external system) */
    public Optional<Operation> single(UUID key) {
        CallResult.Response r = definite(client.status(key, ids.next()));
        if (r.status() == 404) {
            return Optional.empty();
        }
        if (r.status() != 200 || r.body() == null) {
            throw unavailable("status answered " + r.status());
        }
        try {
            return Optional.of(parse(r.body()));
        } catch (RuntimeException e) {
            throw unavailable("unreadable status body");
        }
    }

    private static CallResult.Response definite(CallResult r) {
        if (r instanceof CallResult.Response h && h.status() != 429 && h.status() != 408 && h.status() < 500
                && h.status() != 401 && h.status() != 403) {
            return h;
        }
        throw unavailable(switch (r) {
            case CallResult.NotSent n -> n.error();
            case CallResult.NoAnswer n -> n.error();
            case CallResult.Response h -> "HTTP " + h.status();
        });
    }

    private static ApiException unavailable(String why) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EXTERNAL_UNAVAILABLE",
                "The external system cannot answer now (" + why + "); nothing was compared");
    }

    static Operation parse(JsonNode n) {
        JsonNode latest = n.get("latestResult");
        boolean result = latest != null && latest.hasNonNull("kind") && "RESULT".equals(latest.get("kind").asString());
        return new Operation(UUID.fromString(n.get("operationKey").asString()), Operation.State.valueOf(n.get("status").asString()),
                n.get("executionCount").asInt(),
                result ? UUID.fromString(latest.get("messageId").asString()) : null,
                result ? latest.get("sequence").asInt() : null,
                result ? ResultOutcome.valueOf(latest.get("outcome").asString()) : null,
                result ? text(latest, "resultCode") : null, result ? text(latest, "message") : null);
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asString() : null;
    }
}
