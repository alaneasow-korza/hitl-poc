package ai.korza.poc.gateway.hitl;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;

/**
 * Validates the access_token Keycloak returns on a successful CIBA poll.
 *
 * <p>Closes the previously-documented "L1 gateway gets a token but never
 * verifies it" gap. Validation now happens on the gateway side so that
 * GRANTED outcomes are anchored in a cryptographically verifiable assertion
 * from Keycloak, not just the bare HTTP response.
 *
 * <p>What we verify:
 * <ul>
 *   <li>JWS signature against the realm's JWKS (signed by Keycloak's realm key).</li>
 *   <li>{@code iss} claim equals the configured issuer.</li>
 *   <li>{@code exp} is in the future (within Nimbus's small clock-skew tolerance).</li>
 *   <li>{@code iat} present.</li>
 *   <li>{@code azp} (authorized party) equals our {@code client_id} — for CIBA
 *       tokens Keycloak sets {@code azp} to the client that initiated the flow,
 *       which is us. ({@code aud} would be "account" by default, so we check
 *       {@code azp} as the more meaningful binding.)</li>
 * </ul>
 *
 * <p>Single responsibility: yes-or-no on a JWT plus extracted claims. The
 * orchestration of "what to do when invalid" lives in {@link CibaApprovalProvider}.
 *
 * <p>Constructor takes a {@link JWKSource}, not a URL — so unit tests can plug
 * in an in-memory key source without standing up a real Keycloak.
 */
public class CibaJwtValidator {

    private static final Logger log = LoggerFactory.getLogger(CibaJwtValidator.class);

    private final ConfigurableJWTProcessor<SecurityContext> processor;
    private final String expectedClientId;

    public CibaJwtValidator(final JWKSource<SecurityContext> jwkSource,
                            final String expectedIssuer,
                            final String expectedClientId) {
        this.expectedClientId = expectedClientId;

        final var keySelector = new JWSVerificationKeySelector<SecurityContext>(
                JWSAlgorithm.RS256, jwkSource);

        final var requiredClaims = Set.of("iss", "exp", "iat");
        final var exactMatch = new JWTClaimsSet.Builder()
                .issuer(expectedIssuer)
                .build();
        final var claimsVerifier = new DefaultJWTClaimsVerifier<SecurityContext>(
                exactMatch, requiredClaims);

        final var p = new DefaultJWTProcessor<SecurityContext>();
        p.setJWSKeySelector(keySelector);
        p.setJWTClaimsSetVerifier(claimsVerifier);
        this.processor = p;
    }

    public Result validate(final String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            return Result.failure("token_missing");
        }
        try {
            final JWTClaimsSet claims = processor.process(accessToken, null);
            final String azp = claims.getStringClaim("azp");
            if (!expectedClientId.equals(azp)) {
                log.warn("JWT azp mismatch: expected={} actual={}", expectedClientId, azp);
                return Result.failure("azp_mismatch");
            }
            return Result.success(claims);
        } catch (RuntimeException e) {
            // Nimbus wraps everything as RuntimeException-equivalent BadJOSEException
            log.warn("JWT validation runtime failure: {}", e.getMessage());
            return Result.failure("runtime: " + e.getMessage());
        } catch (Exception e) {
            log.warn("JWT validation failure: {}", e.getMessage());
            return Result.failure(e.getMessage());
        }
    }

    /**
     * Outcome of a single validation. {@code claims} is non-null iff
     * {@code valid} is true.
     */
    public record Result(boolean valid, JWTClaimsSet claims, String reason) {
        public static Result success(JWTClaimsSet claims) {
            return new Result(true, claims, null);
        }

        public static Result failure(String reason) {
            return new Result(false, null, reason);
        }
    }
}
