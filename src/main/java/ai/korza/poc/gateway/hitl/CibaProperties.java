package ai.korza.poc.gateway.hitl;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Configuration for the gateway's CIBA approval provider — Stage 7.
 *
 * <p>The gateway is a confidential OIDC client. On a CIBA-policy tool call it
 * POSTs to the IdP's backchannel-auth endpoint with a {@code binding_message},
 * gets back an {@code auth_req_id}, and polls the IdP's token endpoint until
 * the approver responds or the request expires.
 *
 * <p>POC simplifications:
 * <ul>
 *   <li>{@code loginHint} is fixed in config — a single hard-coded approver.
 *       Production would resolve this per-request (e.g. from an MCP session
 *       attribute carrying the operator identity).</li>
 *   <li>The returned access token is logged but <strong>not</strong> used to
 *       authorise the downstream backend call. Architecture.md §13 calls this
 *       L1 ("gate-only"). L2 would forward the token as the actor identity.</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "rsa.hitl.ciba")
public record CibaProperties(
        String issuer,
        String clientId,
        String clientSecret,
        String loginHint,
        String scope,
        Duration pollInterval,
        int maxPollAttempts
) {

    private static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(5);
    private static final int DEFAULT_MAX_POLL_ATTEMPTS = 120;
    private static final String DEFAULT_SCOPE = "openid";

    public CibaProperties {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("rsa.hitl.ciba.issuer must be set");
        }
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("rsa.hitl.ciba.client-id must be set");
        }
        if (clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalArgumentException("rsa.hitl.ciba.client-secret must be set");
        }
        if (loginHint == null || loginHint.isBlank()) {
            throw new IllegalArgumentException("rsa.hitl.ciba.login-hint must be set");
        }
        scope = (scope == null || scope.isBlank()) ? DEFAULT_SCOPE : scope;
        pollInterval = (pollInterval != null && !pollInterval.isNegative() && !pollInterval.isZero())
                ? pollInterval : DEFAULT_POLL_INTERVAL;
        if (maxPollAttempts <= 0) {
            maxPollAttempts = DEFAULT_MAX_POLL_ATTEMPTS;
        }
        issuer = trimTrailingSlash(issuer);
    }

    public String backchannelAuthEndpoint() {
        return issuer + "/protocol/openid-connect/ext/ciba/auth";
    }

    public String tokenEndpoint() {
        return issuer + "/protocol/openid-connect/token";
    }

    private static String trimTrailingSlash(final String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
