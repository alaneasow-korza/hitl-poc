package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalDecision;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.common.ElicitationMethod;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CIBA-mode approval (architecture.md §13). Fully out-of-band: the gateway
 * never talks to the MCP client; instead it asks the IdP (Keycloak) to reach
 * the approver via its configured Authentication Channel and polls until the
 * IdP says yes / no / expired.
 *
 * <p>Flow:
 * <ol>
 *   <li>POST {@code /ext/ciba/auth} with login_hint + binding_message → get
 *       an {@code auth_req_id}.</li>
 *   <li>Poll {@code /token} with grant_type=ciba + auth_req_id. While the
 *       approver hasn't acted, the IdP returns {@code authorization_pending}.
 *       Sleep the configured interval (respecting {@code slow_down}) and
 *       retry.</li>
 *   <li>Stop on the first terminal outcome:
 *       <ul>
 *         <li>200 with tokens → GRANTED. Tokens are recorded as evidence
 *             but L1 doesn't pass them downstream.</li>
 *         <li>{@code access_denied} → DECLINED.</li>
 *         <li>{@code expired_token} → EXPIRED.</li>
 *         <li>Bounded wait exceeded → EXPIRED.</li>
 *       </ul>
 *   </li>
 * </ol>
 *
 * <p>The {@code exchange} arg is unused — CIBA is fully decoupled from the MCP
 * session. Kept on the interface for FORM/URL providers (architecture.md §5
 * note on the port shape).
 */
@Component
public class CibaApprovalProvider implements ApprovalProvider {

    private static final Logger log = LoggerFactory.getLogger(CibaApprovalProvider.class);

    private final KeycloakCibaClient keycloak;
    private final CibaProperties cibaProperties;
    private final ElicitationProperties elicitationProperties;
    private final Clock clock;
    private final CibaJwtValidator jwtValidator;

    public CibaApprovalProvider(final KeycloakCibaClient keycloak,
                                final CibaProperties cibaProperties,
                                final ElicitationProperties elicitationProperties,
                                final Clock clock,
                                final CibaJwtValidator jwtValidator) {
        this.keycloak = keycloak;
        this.cibaProperties = cibaProperties;
        this.elicitationProperties = elicitationProperties;
        this.clock = clock;
        this.jwtValidator = jwtValidator;
    }

    @Override
    public ElicitationMethod method() {
        return ElicitationMethod.CIBA;
    }

    @Override
    public ApprovalOutcome request(final ApprovalContext context, final McpSyncServerExchange exchange) {
        final String bindingMessage = buildBindingMessage(context);
        final Duration deadline = elicitationProperties.effectiveTimeout();
        final Instant start = clock.instant();
        final Instant hardStop = start.plus(deadline);

        log.info(">> ELICIT CIBA  {} ({}) binding=\"{}\" wait={}",
                context.toolName(), context.arguments(), bindingMessage, deadline);

        final KeycloakCibaClient.BackchannelAuthResponse auth;
        try {
            auth = keycloak.initiate(bindingMessage);
        } catch (CibaProtocolException e) {
            log.error("CIBA initiate failed for {}: {}", context.toolName(), e.getMessage());
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "ciba_initiate_failed", "cause", String.valueOf(e.getMessage())));
        }

        Duration interval = pickInterval(auth.interval());
        int attempt = 0;

        while (clock.instant().isBefore(hardStop) && attempt < cibaProperties.maxPollAttempts()) {
            sleep(interval);
            attempt++;

            final KeycloakCibaClient.TokenPollResult poll;
            try {
                poll = keycloak.poll(auth.authReqId());
            } catch (CibaProtocolException e) {
                log.error("CIBA poll #{} failed for {}: {}", attempt, context.toolName(), e.getMessage());
                return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                        Map.of("reason", "ciba_poll_failed",
                               "authReqId", auth.authReqId(),
                               "cause", String.valueOf(e.getMessage())));
            }

            switch (poll.outcome()) {
                case GRANTED -> {
                    final CibaJwtValidator.Result jwtResult = jwtValidator.validate(poll.accessToken());
                    if (!jwtResult.valid()) {
                        log.error("<< ELICIT CIBA  {} -> EXPIRED (Keycloak returned tokens but JWT validation failed: {})",
                                context.toolName(), jwtResult.reason());
                        return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                                Map.of("via", "ciba",
                                       "authReqId", auth.authReqId(),
                                       "reason", "token_validation_failed",
                                       "cause", String.valueOf(jwtResult.reason())));
                    }
                    log.info("<< ELICIT CIBA  {} -> GRANTED (auth_req_id={}, polls={}, sub={})",
                            context.toolName(), auth.authReqId(), attempt,
                            safeSub(jwtResult));
                    return new ApprovalOutcome(ApprovalDecision.GRANTED,
                            buildGrantedEvidence(auth.authReqId(), poll, jwtResult));
                }
                case DENIED -> {
                    log.info("<< ELICIT CIBA  {} -> DECLINED (auth_req_id={}, polls={})",
                            context.toolName(), auth.authReqId(), attempt);
                    return new ApprovalOutcome(ApprovalDecision.DECLINED,
                            Map.of("via", "ciba", "authReqId", auth.authReqId(),
                                   "reason", "access_denied"));
                }
                case EXPIRED -> {
                    log.warn("<< ELICIT CIBA  {} -> EXPIRED (IdP, auth_req_id={}, polls={})",
                            context.toolName(), auth.authReqId(), attempt);
                    return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                            Map.of("via", "ciba", "authReqId", auth.authReqId(),
                                   "reason", "expired_token"));
                }
                case UNKNOWN_ERROR -> {
                    log.error("<< ELICIT CIBA  {} -> EXPIRED (IdP error code={} description={})",
                            context.toolName(), poll.errorCode(), poll.errorDescription());
                    return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                            Map.of("via", "ciba", "authReqId", auth.authReqId(),
                                   "reason", "idp_error",
                                   "error", String.valueOf(poll.errorCode())));
                }
                case SLOW_DOWN -> {
                    interval = interval.plusSeconds(5);
                    log.info(".. CIBA POLL    slow_down received, interval bumped to {}", interval);
                }
                case PENDING -> {
                    if (attempt == 1 || attempt % 6 == 0) {
                        log.info(".. CIBA POLL    pending (attempt={}, elapsed={})",
                                attempt, Duration.between(start, clock.instant()));
                    }
                }
            }
        }

        log.warn("!! ELICIT CIBA TIMEOUT {} after {} polls / {} — returning EXPIRED",
                context.toolName(), attempt, Duration.between(start, clock.instant()));
        return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                Map.of("via", "ciba", "authReqId", auth.authReqId(),
                       "reason", "gateway_timeout",
                       "polls", attempt));
    }

    private Duration pickInterval(final Duration idpHint) {
        if (idpHint == null || idpHint.isZero() || idpHint.isNegative()) {
            return cibaProperties.pollInterval();
        }
        // Take the larger of the two — never poll faster than the IdP suggests.
        return idpHint.compareTo(cibaProperties.pollInterval()) >= 0
                ? idpHint : cibaProperties.pollInterval();
    }

    private static String buildBindingMessage(final ApprovalContext context) {
        return sanitizeBindingMessage("approve_" + context.toolName());
    }

    /**
     * Coerce a string into Keycloak's CIBA binding_message contract.
     *
     * <p>Keycloak validates binding_message with these rules (enforced in
     * {@code BackchannelAuthenticationEndpoint} and surfaced as the error
     * {@code invalid_binding_message: must be max 50 characters in length and
     * must contain only basic plain-text characters without spaces}):
     * <ul>
     *   <li>Max 50 characters.</li>
     *   <li>Only {@code [a-zA-Z0-9_.-]} — alphanumeric plus underscore,
     *       period, and hyphen. <strong>No spaces, no punctuation, no braces,
     *       no equals signs.</strong></li>
     * </ul>
     *
     * <p>This rules out human-friendly messages like
     * {@code "Approve calculator_export_audit_log with arguments {}"}. We
     * fall back to {@code "approve_<toolName>"} — the approval page (which
     * we own) still shows the full args via {@link ApprovalContext} in its
     * own logging, so visibility isn't lost; the binding_message becomes a
     * stable, short identifier.
     *
     * <p>Package-private for direct testing.
     */
    static String sanitizeBindingMessage(final String raw) {
        if (raw == null || raw.isBlank()) {
            return "approval";
        }
        final String sanitized = raw.replaceAll("[^a-zA-Z0-9_.-]", "_");
        return sanitized.length() > 50 ? sanitized.substring(0, 50) : sanitized;
    }

    private static Map<String, Object> buildGrantedEvidence(final String authReqId,
                                                            final KeycloakCibaClient.TokenPollResult poll,
                                                            final CibaJwtValidator.Result jwtResult) {
        final Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("via", "ciba");
        evidence.put("authReqId", authReqId);
        // L1 records the access token presence but never forwards it. The
        // length lets ops verify "we got something back" without leaking the
        // token into logs / audit dumps.
        evidence.put("hasAccessToken", poll.accessToken() != null);
        evidence.put("hasIdToken", poll.idToken() != null);
        // JWT was signature- and claim-verified against Keycloak's JWKS.
        evidence.put("jwtVerified", true);
        final String sub = safeSub(jwtResult);
        if (sub != null) {
            evidence.put("verifiedSub", sub);
        }
        return evidence;
    }

    private static String safeSub(final CibaJwtValidator.Result jwtResult) {
        if (jwtResult == null || jwtResult.claims() == null) {
            return null;
        }
        return jwtResult.claims().getSubject();
    }

    private static void sleep(final Duration interval) {
        try {
            Thread.sleep(interval.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CibaProtocolException("CIBA poll sleep interrupted", e);
        }
    }
}
