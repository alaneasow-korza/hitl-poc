package ai.korza.poc.authchannel;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import ai.korza.poc.authchannel.config.AuthChannelProperties;
import ai.korza.poc.authchannel.notification.SlackProperties;

/**
 * Keycloak CIBA Authentication-Channel app — the "phone" in the OIDC CIBA
 * flow. Architecture.md §13 (Stage 7).
 *
 * <p>Three responsibilities:
 * <ol>
 *   <li>Receive Keycloak's HTTP-channel POST when a CIBA auth has been
 *       initiated (binding_message, login_hint, bearer token). Acknowledge
 *       with 200 OK.</li>
 *   <li>Render a browser-facing approval page so a real human can act on
 *       the binding_message.</li>
 *   <li>POST the user's decision back to Keycloak's CIBA callback endpoint
 *       (SUCCEED / CANCELLED), using the bearer token Keycloak gave us.</li>
 * </ol>
 *
 * <p>Runs as a separate Spring Boot process on a separate port. Independent
 * of the gateway and the calculator — Keycloak is the only thing that
 * connects them. This separation models the production shape where the
 * channel app is a different deployable owned by IAM, not by the gateway team.
 */
@SpringBootApplication(scanBasePackages = "ai.korza.poc.authchannel")
@EnableConfigurationProperties({AuthChannelProperties.class, SlackProperties.class})
public class AuthChannelApplication {
    public static void main(final String[] args) {
        SpringApplication.run(AuthChannelApplication.class, args);
    }
}
