package ai.korza.poc.gateway.hitl;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link CibaJwtValidator}. Generates an in-memory RSA key,
 * uses it as the JWKS source, signs tokens with it, and feeds them through
 * the validator. No live Keycloak required.
 */
class CibaJwtValidatorTest {

    private static final String ISSUER = "http://localhost:9090/realms/rsa-hitl";
    private static final String CLIENT_ID = "rsa-hitl-gateway";

    private static RSAKey signingKey;
    private static CibaJwtValidator validator;

    @BeforeAll
    static void setUpAll() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("test-key-1").generate();
        final JWKSource<SecurityContext> jwks = new ImmutableJWKSet<>(new JWKSet(signingKey));
        validator = new CibaJwtValidator(jwks, ISSUER, CLIENT_ID);
    }

    @Test
    void validates_wellFormedTokenSignedByKnownKey() throws Exception {
        final String token = sign(claims()
                .subject("approver@rsa.dev")
                .build());

        final CibaJwtValidator.Result result = validator.validate(token);

        assertThat(result.valid()).isTrue();
        assertThat(result.claims().getSubject()).isEqualTo("approver@rsa.dev");
        assertThat(result.reason()).isNull();
    }

    @Test
    void rejects_tokenSignedByUnknownKey() throws Exception {
        final RSAKey strangerKey = new RSAKeyGenerator(2048).keyID("stranger").generate();
        final JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(strangerKey.getKeyID()).build();
        final SignedJWT jwt = new SignedJWT(header, claims().build());
        jwt.sign(new RSASSASigner(strangerKey));

        final CibaJwtValidator.Result result = validator.validate(jwt.serialize());

        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).isNotNull();
    }

    @Test
    void rejects_tokenWithWrongIssuer() throws Exception {
        final String token = sign(claims()
                .issuer("http://malicious.example/realms/x")
                .build());

        final CibaJwtValidator.Result result = validator.validate(token);

        assertThat(result.valid()).isFalse();
    }

    @Test
    void rejects_tokenWithExpiredExp() throws Exception {
        final Instant past = Instant.now().minusSeconds(3600);
        final String token = sign(claims()
                .expirationTime(Date.from(past))
                .issueTime(Date.from(past.minusSeconds(60)))
                .build());

        final CibaJwtValidator.Result result = validator.validate(token);

        assertThat(result.valid()).isFalse();
    }

    @Test
    void rejects_tokenWithAzpNotMatchingClientId() throws Exception {
        final String token = sign(claims()
                .claim("azp", "some-other-client")
                .build());

        final CibaJwtValidator.Result result = validator.validate(token);

        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).isEqualTo("azp_mismatch");
    }

    @Test
    void rejects_tokenMissingRequiredClaims() throws Exception {
        // No iss / exp / iat — required by DefaultJWTClaimsVerifier
        final JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(signingKey.getKeyID()).build();
        final SignedJWT jwt = new SignedJWT(header, new JWTClaimsSet.Builder()
                .subject("approver")
                .build());
        jwt.sign(new RSASSASigner(signingKey));

        final CibaJwtValidator.Result result = validator.validate(jwt.serialize());

        assertThat(result.valid()).isFalse();
    }

    @Test
    void rejects_nullToken() {
        assertThat(validator.validate(null).valid()).isFalse();
        assertThat(validator.validate(null).reason()).isEqualTo("token_missing");
    }

    @Test
    void rejects_blankToken() {
        assertThat(validator.validate("   ").valid()).isFalse();
    }

    @Test
    void rejects_garbageToken() {
        final CibaJwtValidator.Result result = validator.validate("not.a.jwt");
        assertThat(result.valid()).isFalse();
    }

    // ----- helpers -----

    /** Default claims for a happy-path token. */
    private static JWTClaimsSet.Builder claims() {
        final Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("approver@rsa.dev")
                .audience(List.of("account"))                              // Keycloak default for CIBA
                .claim("azp", CLIENT_ID)                                   // what we actually check
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
    }

    private static String sign(final JWTClaimsSet claimsSet) throws Exception {
        final JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(signingKey.getKeyID())
                .build();
        final SignedJWT jwt = new SignedJWT(header, claimsSet);
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }
}
