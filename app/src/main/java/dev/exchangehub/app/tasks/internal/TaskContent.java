package dev.exchangehub.app.tasks.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.tasks.OperationType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/** Validated, normalized task content and its hash (spec §3: {@code contentHash}). */
record TaskContent(OperationType type, String reference, BigDecimal amount, String comment) {

    private static final Pattern REFERENCE = Pattern.compile("^[A-Za-z0-9-]{3,64}$");
    private static final Pattern AMOUNT = Pattern.compile("^[0-9]{1,8}(\\.[0-9]{1,2})?$");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000");

    /** @throws ApiException 422 VALIDATION_FAILED with the list of field errors */
    static TaskContent of(TaskDtos.TaskInput in) {
        List<ApiException.FieldError> errors = new ArrayList<>();
        OperationType type = null;
        if (in == null) {
            throw ApiException.malformed("Request body is required");
        }
        try {
            type = in.operationType() == null ? null : OperationType.valueOf(in.operationType());
        } catch (IllegalArgumentException e) {
            // reported below
        }
        if (type == null) {
            errors.add(new ApiException.FieldError("operationType", "must be one of ISSUE_CERTIFICATE, UPDATE_ADDRESS, CLOSE_CONTRACT"));
        }
        String reference = in.reference() == null ? null : in.reference().trim();
        if (reference == null || !REFERENCE.matcher(reference).matches()) {
            errors.add(new ApiException.FieldError("reference", "3-64 characters: letters, digits, hyphen"));
        }
        BigDecimal amount = null;
        if (in.amount() != null && !in.amount().isBlank()) {
            String a = in.amount().trim();
            if (!AMOUNT.matcher(a).matches() || new BigDecimal(a).compareTo(MAX_AMOUNT) > 0) {
                errors.add(new ApiException.FieldError("amount", "decimal from 0 to 10000000 with at most two decimals"));
            } else {
                amount = new BigDecimal(a);
            }
        }
        String comment = in.comment() == null ? null : in.comment().trim();
        if (comment != null && comment.isEmpty()) {
            comment = null;
        }
        if (comment != null && comment.length() > 500) {
            errors.add(new ApiException.FieldError("comment", "at most 500 characters"));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Validation failed", errors);
        }
        return new TaskContent(type, reference, amount, comment);
    }

    /** SHA-256 of the canonical form: 100.00 equals 100, edge whitespace and empty comment do not matter. */
    String hash() {
        String canonical = String.join("\n", type.name(), reference,
                amount == null ? "" : amount.stripTrailingZeros().toPlainString(), comment == null ? "" : comment);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
