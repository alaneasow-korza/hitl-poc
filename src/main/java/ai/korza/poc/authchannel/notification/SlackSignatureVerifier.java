package ai.korza.poc.authchannel.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Verifies Slack interactivity POSTs as documented at
 * <a href="https://api.slack.com/authentication/verifying-requests-from-slack">slack.com</a>.
 *
 * <p>Slack signs every interactivity / event request with:
 * <pre>
 *   sigBase  = "v0:" + X-Slack-Request-Timestamp + ":" + rawBody
 *   expected = "v0=" + hex(HMAC-SHA256(signingSecret, sigBase))
 * </pre>
 *
 * <p>We require:
 * <ol>
 *   <li>Timestamp within {@link SlackProperties#signatureMaxAge()} of now —
 *       defends against replay.</li>
 *   <li>HMAC matches via constant-time compare —
 *       {@link MessageDigest#isEqual} — defends against timing-side-channels.</li>
 * </ol>
 *
 * <p>Single responsibility: produces a boolean for "is this request from
 * Slack?". The controller does the rest.
 */
@Component
@ConditionalOnProperty(prefix = "rsa.hitl.authchannel.slack", name = "enabled", havingValue = "true")
public class SlackSignatureVerifier {

    private static final Logger log = LoggerFactory.getLogger(SlackSignatureVerifier.class);
    private static final String VERSION = "v0";

    private final SlackProperties properties;
    private final Clock clock;
    // Emits a one-shot diagnostic on the first mismatch so we have the full
    // signing-context to compare against Slack — without flooding logs on
    // repeated bad requests.
    private final AtomicBoolean diagnosticEmitted = new AtomicBoolean(false);

    public SlackSignatureVerifier(final SlackProperties properties, final Clock clock) {
        this.properties = properties;
        this.clock = clock;
        final String s = properties.signingSecret();
        if (s != null && s.length() >= 8) {
            log.info("SlackSignatureVerifier loaded signing secret: head='{}' tail='{}' length={}",
                    s.substring(0, 4), s.substring(s.length() - 4), s.length());
        } else {
            log.warn("SlackSignatureVerifier loaded signing secret with unusual length: {}",
                    s == null ? "(null)" : s.length());
        }
    }

    /**
     * Verify a Slack signature against the raw request body.
     *
     * @param timestampHeader value of {@code X-Slack-Request-Timestamp} (seconds since epoch as a string).
     * @param signatureHeader value of {@code X-Slack-Signature} ({@code v0=<hex>}).
     * @param rawBody         the exact bytes of the request body as Slack sent them.
     *                       Must be captured before any form-parsing or re-encoding.
     * @return true iff the signature is valid AND the timestamp is within tolerance.
     */
    public boolean verify(final String timestampHeader, final String signatureHeader, final String rawBody) {
        if (Boolean.FALSE.equals(properties.signatureVerificationEnabled())) {
            // Unsafe bypass — documented in README. Loud WARN once per call so
            // ops can't miss it in production logs.
            log.warn("!! SLACK SIGNATURE VERIFICATION BYPASSED (rsa.hitl.authchannel.slack.signature-verification-enabled=false) " +
                    "— accepting request without HMAC check. NEVER use this in production.");
            return true;
        }

        if (timestampHeader == null || timestampHeader.isBlank()
                || signatureHeader == null || signatureHeader.isBlank()
                || rawBody == null) {
            log.warn("Slack signature check: missing header(s) or body");
            return false;
        }

        final Instant timestamp;
        try {
            timestamp = Instant.ofEpochSecond(Long.parseLong(timestampHeader));
        } catch (NumberFormatException e) {
            log.warn("Slack signature check: non-numeric timestamp '{}'", timestampHeader);
            return false;
        }

        final Duration age = Duration.between(timestamp, clock.instant()).abs();
        if (age.compareTo(properties.signatureMaxAge()) > 0) {
            log.warn("Slack signature check: timestamp age {} exceeds max {} — possible replay",
                    age, properties.signatureMaxAge());
            return false;
        }

        final String sigBase = VERSION + ":" + timestampHeader + ":" + rawBody;
        final String expected = VERSION + "=" + hmacSha256Hex(properties.signingSecret(), sigBase);

        // MessageDigest.isEqual is constant-time per the JCA spec.
        final boolean match = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signatureHeader.getBytes(StandardCharsets.UTF_8));

        if (!match) {
            if (diagnosticEmitted.compareAndSet(false, true)) {
                final String secret = properties.signingSecret();
                log.warn("Slack signature DIAGNOSTIC (one-shot): " +
                                "ts='{}' bodyLen={} secretLen={} " +
                                "bodyHead={} bodyTail={} expected={} headerSig={}",
                        timestampHeader,
                        rawBody.length(),
                        secret == null ? 0 : secret.length(),
                        rawBody.substring(0, Math.min(60, rawBody.length())),
                        rawBody.substring(Math.max(0, rawBody.length() - 60)),
                        expected,
                        signatureHeader);
            } else {
                log.warn("Slack signature check: HMAC mismatch (header={} expected_prefix={})",
                        signatureHeader, expected.substring(0, Math.min(8, expected.length())));
            }
        }
        return match;
    }

    private static String hmacSha256Hex(final String key, final String data) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("HmacSHA256 unavailable — JRE misconfigured", e);
        } catch (java.security.InvalidKeyException e) {
            throw new IllegalStateException("Invalid HMAC key", e);
        }
    }
}
