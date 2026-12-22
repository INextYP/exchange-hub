package dev.exchangehub.app.inbound;

import dev.exchangehub.app.tasks.MessageKind;
import dev.exchangehub.app.tasks.ResultOutcome;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Parsing and schema check of {@code ResultMessage} (contracts/emulator.openapi.yaml). Pure. */
final class MessageParser {

    record Parsed(UUID messageId, UUID operationKey, int sequence, MessageKind kind, ResultOutcome outcome, String resultCode, String message) { }

    /** Either {@code parsed} or a quarantine {@code reason} with {@code detail}. */
    record Result(Parsed parsed, String reason, String detail) {
        static Result ok(Parsed p) {
            return new Result(p, null, null);
        }

        static Result bad(String reason, String detail) {
            return new Result(null, reason, detail);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private MessageParser() { }

    static Result parse(byte[] body) {
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (RuntimeException e) {
            return Result.bad("UNPARSEABLE", "not valid JSON");
        }
        if (root == null || root.isMissingNode()) {
            return Result.bad("UNPARSEABLE", "empty body");
        }
        if (!root.isObject()) {
            return schema("body is not a JSON object");
        }
        UUID messageId = uuid(root, "messageId");
        if (messageId == null) {
            return schema("messageId must be a UUID");
        }
        UUID operationKey = uuid(root, "operationKey");
        if (operationKey == null) {
            return schema("operationKey must be a UUID");
        }
        JsonNode seq = root.path("sequence");
        if (!seq.isIntegralNumber() || !seq.canConvertToInt() || seq.intValue() < 1) {
            return schema("sequence must be an integer >= 1");
        }
        MessageKind kind;
        try {
            kind = root.path("kind").isString() ? MessageKind.valueOf(root.path("kind").asString()) : null;
        } catch (IllegalArgumentException e) {
            kind = null;
        }
        if (kind == null) {
            return schema("kind must be PROGRESS or RESULT");
        }
        JsonNode out = root.path("outcome");
        ResultOutcome outcome = null;
        if (!out.isMissingNode() && !out.isNull()) {
            try {
                outcome = out.isString() ? ResultOutcome.valueOf(out.asString()) : null;
            } catch (IllegalArgumentException e) {
                outcome = null;
            }
            if (outcome == null) {
                return schema("outcome must be SUCCEEDED or FAILED");
            }
        }
        if (kind == MessageKind.RESULT && outcome == null) {
            return schema("outcome is required for RESULT");
        }
        if (kind == MessageKind.PROGRESS && outcome != null) {
            return schema("outcome must be null for PROGRESS");
        }
        JsonNode produced = root.path("producedAt");
        try {
            if (!produced.isString()) {
                return schema("producedAt must be a date-time");
            }
            OffsetDateTime.parse(produced.asString());
        } catch (DateTimeParseException e) {
            return schema("producedAt must be a date-time");
        }
        if (!nullableString(root.path("resultCode")) || !nullableString(root.path("message"))) {
            return schema("resultCode and message must be strings or null");
        }
        return Result.ok(new Parsed(messageId, operationKey, seq.intValue(), kind, outcome, text(root.path("resultCode")), text(root.path("message"))));
    }

    private static Result schema(String detail) {
        return Result.bad("SCHEMA_VIOLATION", detail);
    }

    private static boolean nullableString(JsonNode n) {
        return n.isMissingNode() || n.isNull() || n.isString();
    }

    private static String text(JsonNode n) {
        return n.isString() ? n.asString() : null;
    }

    private static UUID uuid(JsonNode root, String field) {
        JsonNode n = root.path(field);
        if (!n.isString() || n.asString().length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(n.asString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
