package dev.exchangehub.app.inbound;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * {@code X-Signature: sha256=hex(HMAC-SHA256(secret, X-Timestamp + "." + body))} with a time window around the given
 * instant (ADR-0006). The comparison runs in constant time. Pure: the caller supplies the instant (Clock, or the
 * {@code received_at} of a stored row).
 */
final class SignatureVerifier {

    enum Result {
        VALID, MISSING_HEADERS, OUT_OF_WINDOW, BAD_SIGNATURE;

        boolean valid() {
            return this == VALID;
        }
    }

    private static final String PREFIX = "sha256=";

    private final byte[] secret;
    private final long windowSeconds;

    SignatureVerifier(String secret, Duration window) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.windowSeconds = window.toSeconds();
    }

    Result verify(byte[] body, String timestamp, String signature, Instant at) {
        if (timestamp == null || signature == null) {
            return Result.MISSING_HEADERS;
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.strip());
        } catch (NumberFormatException e) {
            return Result.MISSING_HEADERS;
        }
        // the signature is computed and compared before the window is judged, so the answer does not tell which failed first
        boolean signatureOk = signatureMatches(body, timestamp, signature);
        if (!signatureOk) {
            return Result.BAD_SIGNATURE;
        }
        return withinWindow(at.getEpochSecond(), ts) ? Result.VALID : Result.OUT_OF_WINDOW;
    }

    /** No overflow for extreme timestamps ({@code Long.MIN_VALUE}): a difference that does not fit in a long is outside the window. */
    private boolean withinWindow(long now, long ts) {
        try {
            return Math.absExact(Math.subtractExact(now, ts)) <= windowSeconds;
        } catch (ArithmeticException e) {
            return false;
        }
    }

    private boolean signatureMatches(byte[] body, String timestamp, String signature) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            byte[] expected = mac.doFinal(body);
            byte[] given = decode(signature);
            return given != null && MessageDigest.isEqual(expected, given);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] decode(String signature) {
        if (!signature.startsWith(PREFIX)) {
            return null;
        }
        try {
            return HexFormat.of().parseHex(signature.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
