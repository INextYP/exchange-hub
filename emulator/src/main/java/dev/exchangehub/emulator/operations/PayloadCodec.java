package dev.exchangehub.emulator.operations;

import dev.exchangehub.emulator.common.ApiException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Validates operation payloads against the contract and produces the canonical form used to compare submissions. */
@Component
public class PayloadCodec {

    public static final List<String> TYPES = List.of("ISSUE_CERTIFICATE", "UPDATE_ADDRESS", "CLOSE_CONTRACT");
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000");
    private static final Pattern REFERENCE = Pattern.compile("^[A-Za-z0-9-]{3,64}$");
    private static final Pattern AMOUNT = Pattern.compile("^[0-9]{1,8}(\\.[0-9]{1,2})?$");

    /** A validated operation content. {@code payload} is canonical JSON (sorted keys, nulls dropped). */
    public record Content(String type, String reference, String amount, String payload, String hash) { }

    private final JsonMapper mapper;

    public PayloadCodec(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public Content parse(String operationType, JsonNode payload) {
        if (operationType == null || !TYPES.contains(operationType)) {
            throw ApiException.badRequest("operationType must be one of " + TYPES);
        }
        if (payload == null || !payload.isObject()) {
            throw ApiException.badRequest("payload must be an object");
        }
        for (String name : payload.propertyNames()) {
            if (!List.of("reference", "amount", "comment").contains(name)) {
                throw ApiException.badRequest("unknown payload field " + name);
            }
        }
        String reference = text(payload, "reference", false);
        if (reference == null || !REFERENCE.matcher(reference).matches()) {
            throw ApiException.badRequest("payload.reference must match ^[A-Za-z0-9-]{3,64}$");
        }
        String amount = text(payload, "amount", true);
        if (amount != null && (!AMOUNT.matcher(amount).matches() || new BigDecimal(amount).compareTo(MAX_AMOUNT) > 0)) {
            throw ApiException.badRequest("payload.amount must be a decimal string 0..10000000 with up to 2 fractions");
        }
        String comment = text(payload, "comment", true);
        if (comment != null && comment.length() > 500) {
            throw ApiException.badRequest("payload.comment must be at most 500 characters");
        }
        TreeMap<String, String> canonical = new TreeMap<>();
        canonical.put("reference", reference);
        if (amount != null) {
            canonical.put("amount", amount);
        }
        if (comment != null) {
            canonical.put("comment", comment);
        }
        String json = mapper.writeValueAsString(canonical);
        return new Content(operationType, reference, amount, json, sha256(operationType + "\n" + json));
    }

    public static UUID uuid(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isString()) {
            throw ApiException.badRequest(field + " must be a UUID string");
        }
        return parseUuid(v.asString(), field);
    }

    public static UUID parseUuid(String s, String what) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(what + " must be a UUID");
        }
    }

    private static String text(JsonNode n, String field, boolean nullable) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) {
            if (!nullable) {
                throw ApiException.badRequest("payload." + field + " is required");
            }
            return null;
        }
        if (!v.isString()) {
            throw ApiException.badRequest("payload." + field + " must be a string");
        }
        return v.asString();
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
