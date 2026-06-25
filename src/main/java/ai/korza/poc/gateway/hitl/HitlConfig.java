package ai.korza.poc.gateway.hitl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

@Configuration
@EnableConfigurationProperties({ElicitationProperties.class, CibaProperties.class})
public class HitlConfig {

    private static final Logger log = LoggerFactory.getLogger(HitlConfig.class);

    @Bean
    public HitlPolicy hitlPolicy(
            @Value("${rsa.hitl.manifest:classpath:agents-and-tools.json}") final Resource manifestResource,
            final ObjectMapper objectMapper) {
        return new JsonFileHitlPolicy(manifestResource, objectMapper);
    }

    /**
     * Jackson 2 ObjectMapper. Spring Boot 4 auto-configures Jackson 3
     * ({@code tools.jackson.*}) only, so anything in this module that needs
     * Jackson 2 (CIBA response parsing, manifest loading) takes this bean.
     */
    @Bean
    public ObjectMapper hitlObjectMapper() {
        return new ObjectMapper();
    }

    /**
     * Virtual-thread executor for bounded-wait elicitation calls.
     *
     * <p>{@code exchange.createElicitation(...)} blocks until the client
     * responds. We submit it to a virtual-thread executor and pair the submit
     * with a {@code Future.get(effectiveTimeout)} — on timeout the elicitation
     * returns {@code EXPIRED} and the tool call fails cleanly without the
     * stuck waiter holding an OS thread. Virtual threads (Java 21) make this
     * essentially free.
     */
    @Bean(destroyMethod = "close")
    public ExecutorService elicitationExecutor() {
        final ThreadFactory factory = new ThreadFactory() {
            private final AtomicLong counter = new AtomicLong();

            @Override
            public Thread newThread(final Runnable r) {
                return Thread.ofVirtual()
                        .name("elicit-vt-" + counter.incrementAndGet())
                        .unstarted(r);
            }
        };
        return Executors.newThreadPerTaskExecutor(factory);
    }

    @Bean
    public ElicitationLogger elicitationLogger(
            final ElicitationProperties properties,
            @Value("${spring.ai.mcp.server.request-timeout:PT20S}") final Duration sdkServerTimeout) {

        log.info("Elicitation timeout configured: timeout={}, min={}, max={}, effective={}",
                properties.timeout(), properties.minTimeout(), properties.maxTimeout(),
                properties.effectiveTimeout());
        log.info("Elicitation bypass-capability-check resolved to: {} (must be false for spec-compliant runs)",
                properties.bypassCapabilityCheck());
        log.info("MCP SDK server request-timeout: {} (must exceed elicitation effective={})",
                sdkServerTimeout, properties.effectiveTimeout());

        if (sdkServerTimeout.compareTo(properties.effectiveTimeout()) <= 0) {
            log.warn("!! MISALIGNED TIMEOUTS — spring.ai.mcp.server.request-timeout ({}) "
                    + "is not greater than rsa.hitl.elicitation effective ({}). "
                    + "The SDK will time out the elicitation before the user can respond, "
                    + "causing EXPIRED outcomes on otherwise-valid approvals. "
                    + "Raise spring.ai.mcp.server.request-timeout above rsa.hitl.elicitation.max-timeout.",
                    sdkServerTimeout, properties.effectiveTimeout());
        }
        return new ElicitationLogger();
    }

    /**
     * JWKS-backed JWT validator for Keycloak-issued access tokens. The JWKS
     * URI is derived from {@link CibaProperties#issuer()} per OIDC
     * convention ({@code <issuer>/protocol/openid-connect/certs}).
     */
    @Bean
    public CibaJwtValidator cibaJwtValidator(final CibaProperties properties) {
        final String jwksUri = properties.issuer() + "/protocol/openid-connect/certs";
        final URL jwksUrl;
        try {
            jwksUrl = new URL(jwksUri);
        } catch (MalformedURLException e) {
            throw new IllegalStateException("Invalid JWKS URI: " + jwksUri, e);
        }
        final JWKSource<SecurityContext> source = JWKSourceBuilder
                .create(jwksUrl)
                .retrying(true)
                .build();
        log.info("CibaJwtValidator wired with JWKS URI: {}", jwksUri);
        return new CibaJwtValidator(source, properties.issuer(), properties.clientId());
    }

    /** Marker bean — used only to ensure the timeout log fires at startup. */
    static final class ElicitationLogger {
    }
}
