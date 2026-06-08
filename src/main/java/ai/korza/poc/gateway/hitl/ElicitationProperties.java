package ai.korza.poc.gateway.hitl;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Bounds the wait for an MCP elicitation response and exposes diagnostic
 * switches around capability handling.
 *
 * <p>Three knobs for timeouts:
 * <ul>
 *   <li>{@code timeout} — the configured wait. Hard ceiling on a single
 *       elicitation.</li>
 *   <li>{@code minTimeout} — guardrail; an oddly-small configured value is
 *       clamped up to this.</li>
 *   <li>{@code maxTimeout} — guardrail; an oddly-large configured value is
 *       clamped down to this.</li>
 * </ul>
 *
 * <p>{@link #effectiveTimeout()} returns the clamped value; consumers should
 * never look at {@link #timeout()} directly when issuing waits.
 *
 * <p>One diagnostic switch:
 * <ul>
 *   <li>{@code bypassCapabilityCheck} — when {@code true}, the
 *       {@code FormApprovalProvider} sends {@code elicitation/create} to the
 *       MCP peer <em>even if the peer didn't declare elicitation capability</em>.
 *       Used to probe clients (e.g. Claude Desktop builds) that natively
 *       support elicitation but don't advertise the capability in their
 *       handshake. Spec-non-compliant by design — leave {@code false} unless
 *       diagnosing such a client. Architecture.md §5 ("the SDK seam").</li>
 * </ul>
 *
 * <p>On {@code TimeoutException} the {@code FormApprovalProvider} returns
 * {@link ai.korza.poc.common.ApprovalDecision#EXPIRED} so the tool call fails
 * cleanly without tearing down the MCP session — see architecture.md §7 (2a).
 */
@ConfigurationProperties(prefix = "rsa.hitl.elicitation")
public record ElicitationProperties(
        Duration timeout,
        Duration minTimeout,
        Duration maxTimeout,
        Boolean bypassCapabilityCheck
) {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration DEFAULT_MIN = Duration.ofSeconds(5);
    private static final Duration DEFAULT_MAX = Duration.ofMinutes(10);

    public ElicitationProperties {
        timeout = (timeout != null) ? timeout : DEFAULT_TIMEOUT;
        minTimeout = (minTimeout != null) ? minTimeout : DEFAULT_MIN;
        maxTimeout = (maxTimeout != null) ? maxTimeout : DEFAULT_MAX;
        bypassCapabilityCheck = (bypassCapabilityCheck != null) ? bypassCapabilityCheck : Boolean.FALSE;
        if (minTimeout.isNegative() || minTimeout.isZero()) {
            throw new IllegalArgumentException(
                    "rsa.hitl.elicitation.min-timeout must be > 0, was " + minTimeout);
        }
        if (minTimeout.compareTo(maxTimeout) > 0) {
            throw new IllegalArgumentException(
                    "rsa.hitl.elicitation.min-timeout (" + minTimeout
                    + ") must be <= max-timeout (" + maxTimeout + ")");
        }
    }

    /**
     * The configured {@link #timeout()} clamped into {@code [minTimeout, maxTimeout]}.
     * Always safe to pass to a blocking wait.
     */
    public Duration effectiveTimeout() {
        if (timeout.compareTo(minTimeout) < 0) {
            return minTimeout;
        }
        if (timeout.compareTo(maxTimeout) > 0) {
            return maxTimeout;
        }
        return timeout;
    }
}
