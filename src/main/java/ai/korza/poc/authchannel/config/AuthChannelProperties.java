package ai.korza.poc.authchannel.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the auth-channel "phone" app.
 *
 * @param issuer            Keycloak realm base, e.g.
 *                          {@code http://localhost:8180/realms/rsa-hitl}.
 *                          Used to build the CIBA callback URL.
 * @param browserBaseUrl    Base URL the auth-channel reports back to humans
 *                          (used when logging the approve link). Defaults to
 *                          {@code http://localhost:9090}.
 */
@ConfigurationProperties(prefix = "rsa.hitl.authchannel")
public record AuthChannelProperties(
        String issuer,
        String browserBaseUrl
) {

    private static final String DEFAULT_BROWSER_BASE = "http://localhost:9090";

    public AuthChannelProperties {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("rsa.hitl.authchannel.issuer must be set");
        }
        issuer = trimTrailingSlash(issuer);
        browserBaseUrl = (browserBaseUrl == null || browserBaseUrl.isBlank())
                ? DEFAULT_BROWSER_BASE : trimTrailingSlash(browserBaseUrl);
    }

    public String callbackEndpoint() {
        return issuer + "/protocol/openid-connect/ext/ciba/auth/callback";
    }

    private static String trimTrailingSlash(final String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
