package dev.exchangehub.app.inbound;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** ADR-0006: HMAC over timestamp + "." + body, window +-300 s, compared in constant time. */
class SignatureVerifierTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef";
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private final SignatureVerifier verifier = new SignatureVerifier(SECRET, Duration.ofSeconds(300));
    private final byte[] body = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

    private static String sign(String ts, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((ts + ".").getBytes(StandardCharsets.UTF_8));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    private SignatureVerifier.Result check(long offsetSeconds, boolean goodSignature) throws Exception {
        String ts = Long.toString(NOW.getEpochSecond() + offsetSeconds);
        String sig = goodSignature ? sign(ts, body) : "sha256=" + "0".repeat(64);
        return verifier.verify(body, ts, sig, NOW);
    }

    @Test
    void acceptsAValidSignatureInsideTheWindow() throws Exception {
        assertThat(check(0, true)).isEqualTo(SignatureVerifier.Result.VALID);
    }

    @Test
    void windowEdgesAreInclusiveAtExactlyPlusMinus300Seconds() throws Exception {
        assertThat(check(-300, true)).isEqualTo(SignatureVerifier.Result.VALID);
        assertThat(check(300, true)).isEqualTo(SignatureVerifier.Result.VALID);
        assertThat(check(-301, true)).isEqualTo(SignatureVerifier.Result.OUT_OF_WINDOW);
        assertThat(check(301, true)).isEqualTo(SignatureVerifier.Result.OUT_OF_WINDOW);
    }

    @Test
    void aWrongSignatureIsRejected() throws Exception {
        assertThat(check(0, false)).isEqualTo(SignatureVerifier.Result.BAD_SIGNATURE);
    }

    @Test
    void aChangedBodyOrTimestampInvalidatesTheSignature() throws Exception {
        String ts = Long.toString(NOW.getEpochSecond());
        String sig = sign(ts, body);
        assertThat(verifier.verify("{\"a\":2}".getBytes(StandardCharsets.UTF_8), ts, sig, NOW)).isEqualTo(SignatureVerifier.Result.BAD_SIGNATURE);
        assertThat(verifier.verify(body, Long.toString(NOW.getEpochSecond() + 1), sig, NOW)).isEqualTo(SignatureVerifier.Result.BAD_SIGNATURE);
    }

    @Test
    void missingOrMalformedHeadersAreRejected() throws Exception {
        String ts = Long.toString(NOW.getEpochSecond());
        String sig = sign(ts, body);
        assertThat(verifier.verify(body, null, sig, NOW)).isEqualTo(SignatureVerifier.Result.MISSING_HEADERS);
        assertThat(verifier.verify(body, ts, null, NOW)).isEqualTo(SignatureVerifier.Result.MISSING_HEADERS);
        assertThat(verifier.verify(body, "yesterday", sig, NOW)).isEqualTo(SignatureVerifier.Result.MISSING_HEADERS);
        assertThat(verifier.verify(body, ts, sig.substring("sha256=".length()), NOW)).isEqualTo(SignatureVerifier.Result.BAD_SIGNATURE);
        assertThat(verifier.verify(body, ts, "sha256=zz", NOW)).isEqualTo(SignatureVerifier.Result.BAD_SIGNATURE);
    }

    @Test
    void theWindowIsMeasuredAgainstTheGivenInstantNotTheCurrentTime() throws Exception {
        // the verifier is pure: the window is measured from whatever instant the caller passes
        String ts = Long.toString(NOW.getEpochSecond());
        String sig = sign(ts, body);
        assertThat(verifier.verify(body, ts, sig, NOW.plusSeconds(3600))).isEqualTo(SignatureVerifier.Result.OUT_OF_WINDOW);
        assertThat(verifier.verify(body, ts, sig, NOW.plusSeconds(10))).isEqualTo(SignatureVerifier.Result.VALID);
    }

    @Test
    void extremeTimestampsAreOutOfTheWindowWithoutOverflow() throws Exception {
        for (String ts : new String[] {Long.toString(Long.MIN_VALUE), Long.toString(Long.MAX_VALUE), Long.toString(Long.MIN_VALUE / 2 - 1), "-1"}) {
            assertThat(verifier.verify(body, ts, sign(ts, body), NOW)).as(ts).isEqualTo(SignatureVerifier.Result.OUT_OF_WINDOW);
        }
        assertThat(verifier.verify(body, "9223372036854775808", sign("9223372036854775808", body), NOW)).as("beyond the long range")
                .isEqualTo(SignatureVerifier.Result.MISSING_HEADERS);
    }
}
