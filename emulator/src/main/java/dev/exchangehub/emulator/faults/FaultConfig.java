package dev.exchangehub.emulator.faults;

import dev.exchangehub.emulator.common.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Fault switches (contract {@code FaultConfig}): one boolean, the rest are non-negative numbers. */
public final class FaultConfig {


    private final Map<String, Object> values;

    private FaultConfig(Map<String, Object> values) {
        this.values = values;
    }

    public static FaultConfig defaults(long executionDelayMs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unavailable", false);
        m.put("loseResponseNext", 0L);
        m.put("loseResponseDelayMs", 10_000L);
        m.put("rejectContentNext", 0L);
        m.put("duplicateDeliveryNext", 0L);
        m.put("resultDelayMs", 0L);
        m.put("reorderNext", 0L);
        m.put("dropResultNext", 0L);
        m.put("rateLimitNext", 0L);
        m.put("executionDelayMs", executionDelayMs);
        return new FaultConfig(m);
    }

    /** Missing keys take their defaults; wrong types or negative numbers are a 400. */
    public static FaultConfig fromJson(JsonNode n, long defaultExecutionDelayMs) {
        if (n == null || !n.isObject()) {
            throw ApiException.badRequest("fault configuration must be a JSON object");
        }
        FaultConfig c = defaults(defaultExecutionDelayMs);
        for (String name : n.propertyNames()) {
            if (!c.values.containsKey(name)) {
                throw ApiException.badRequest("unknown fault switch " + name);
            }
        }
        for (String key : c.values.keySet()) {
            JsonNode v = n.get(key);
            if (v == null || v.isNull()) {
                continue;
            }
            if (key.equals("unavailable")) {
                if (!v.isBoolean()) {
                    throw ApiException.badRequest(key + " must be a boolean");
                }
                c.values.put(key, v.asBoolean());
            } else {
                if (!v.isIntegralNumber() || v.asLong() < 0) {
                    throw ApiException.badRequest(key + " must be a non-negative integer");
                }
                c.values.put(key, v.asLong());
            }
        }
        return c;
    }

    public boolean unavailable() {
        return (Boolean) values.get("unavailable");
    }

    public long count(Counter counter) {
        return number(counter.key());
    }

    public long number(String name) {
        return (Long) values.get(name);
    }

    FaultConfig withCount(Counter counter, long value) {
        Map<String, Object> m = new LinkedHashMap<>(values);
        m.put(counter.key(), value);
        return new FaultConfig(m);
    }

    public ObjectNode toJson(JsonMapper mapper) {
        ObjectNode n = mapper.createObjectNode();
        values.forEach((k, v) -> {
            if (v instanceof Boolean b) {
                n.put(k, b);
            } else {
                n.put(k, (Long) v);
            }
        });
        return n;
    }
}
