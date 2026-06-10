package ai.korza.poc.authchannel.notification;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests Slack's signature verification per the documented contract:
 *
 * <pre>
 *   sigBase  = "v0:" + X-Slack-Request-Timestamp + ":" + rawBody
 *   expected = "v0=" + hex(HMAC-SHA256(signingSecret, sigBase))
 * </pre>
 *
 * <p>Plus replay-window enforcement and constant-time comparison.
 */
class SlackSignatureVerifierTest {

    private static final String SIGNING_SECRET = "test-signing-secret-do-not-use-anywhere-real";
    private static final Instant FIXED_NOW = Instant.parse("2026-06-11T12:00:00Z");

    private SlackSignatureVerifier verifier;
    private SlackProperties properties;

    @BeforeEach
    void setUp() {
        // SlackProperties demands all-or-nothing when enabled=true; minimal viable
        // config for the verifier.
        properties = new SlackProperties(
                true,
                "xoxb-test",
                SIGNING_SECRET,
                "U0TEST",
                List.of("U0TEST"),
                Duration.ofMinutes(5),
                Boolean.TRUE
        );
        verifier = new SlackSignatureVerifier(properties, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
    }

    @Test
    void verify_returnsTrue_forValidSignatureAndTimestamp() {
        final String timestamp = String.valueOf(FIXED_NOW.getEpochSecond());
        final String body = "payload=%7B%22user%22%3A%7B%22id%22%3A%22U0TEST%22%7D%7D";
        final String signature = sign(timestamp, body);

        assertThat(verifier.verify(timestamp, signature, body)).isTrue();
    }

    @Test
    void verify_returnsFalse_forMismatchedSignature() {
        final String timestamp = String.valueOf(FIXED_NOW.getEpochSecond());
        final String body = "payload=irrelevant";
        final String tampered = "v0=" + "0".repeat(64);

        assertThat(verifier.verify(timestamp, tampered, body)).isFalse();
    }

    @Test
    void verify_returnsFalse_whenBodyTamperedAfterSigning() {
        final String timestamp = String.valueOf(FIXED_NOW.getEpochSecond());
        final String original = "payload=action%3Dapprove";
        final String tamperedBody = "payload=action%3Ddecline";
        final String signature = sign(timestamp, original);

        assertThat(verifier.verify(timestamp, signature, tamperedBody)).isFalse();
    }

    @Test
    void verify_returnsFalse_whenTimestampOlderThanMaxAge() {
        final long oldTs = FIXED_NOW.minus(Duration.ofMinutes(10)).getEpochSecond();
        final String body = "payload=replay-attempt";
        final String signature = sign(String.valueOf(oldTs), body);

        assertThat(verifier.verify(String.valueOf(oldTs), signature, body)).isFalse();
    }

    @Test
    void verify_returnsFalse_whenTimestampInFutureBeyondMaxAge() {
        final long futureTs = FIXED_NOW.plus(Duration.ofMinutes(10)).getEpochSecond();
        final String body = "payload=future";
        final String signature = sign(String.valueOf(futureTs), body);

        assertThat(verifier.verify(String.valueOf(futureTs), signature, body)).isFalse();
    }

    @Test
    void verify_returnsTrue_whenTimestampWithinMaxAgeWindow() {
        // 4-min-old timestamp; max-age is 5 min → should pass.
        final long ts = FIXED_NOW.minus(Duration.ofMinutes(4)).getEpochSecond();
        final String body = "payload=just-in-time";
        final String signature = sign(String.valueOf(ts), body);

        assertThat(verifier.verify(String.valueOf(ts), signature, body)).isTrue();
    }

    @Test
    void verify_returnsFalse_forMissingHeaders() {
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());
        assertThat(verifier.verify(null, "v0=deadbeef", "body")).isFalse();
        assertThat(verifier.verify(ts, null, "body")).isFalse();
        assertThat(verifier.verify(ts, "v0=deadbeef", null)).isFalse();
        assertThat(verifier.verify("", "v0=deadbeef", "body")).isFalse();
        assertThat(verifier.verify(ts, "", "body")).isFalse();
    }

    @Test
    void verify_returnsFalse_forNonNumericTimestamp() {
        assertThat(verifier.verify("not-a-number", "v0=deadbeef", "body")).isFalse();
    }

    @Test
    void verify_returnsTrue_whenSignatureVerificationDisabled_evenForBogusSignature() {
        final SlackProperties bypassProps = new SlackProperties(
                true,
                "xoxb-test",
                SIGNING_SECRET,
                "U0TEST",
                List.of("U0TEST"),
                Duration.ofMinutes(5),
                Boolean.FALSE  // bypass on
        );
        final SlackSignatureVerifier bypassVerifier = new SlackSignatureVerifier(
                bypassProps, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        // Anything goes — bad sig, ancient timestamp, missing body all pass.
        assertThat(bypassVerifier.verify("0", "v0=deadbeef", "anything")).isTrue();
        assertThat(bypassVerifier.verify(null, null, null)).isTrue();
    }

    /** Helper: produce a Slack-style v0 signature exactly the way Slack does. */
    private static String sign(final String timestamp, final String body) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SIGNING_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            final byte[] hmac = mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8));
            return "v0=" + HexFormat.of().formatHex(hmac);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
