package ai.korza.poc.gateway.hitl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Thin HTTP wrapper around Keycloak's CIBA endpoints. Single responsibility:
 * speak OIDC CIBA to the IdP. Does not interpret approval semantics — that's
 * {@link CibaApprovalProvider}'s job.
 *
 * <p>Uses {@code java.net.http.HttpClient} (built-in, no extra deps). All
 * blocking calls are short and bounded; the caller already runs on a virtual
 * thread (the elicitation executor).
 */
@Component
public class KeycloakCibaClient {

    private static final Logger log = LoggerFactory.getLogger(KeycloakCibaClient.class);

    private final CibaProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient http;

    public KeycloakCibaClient(final CibaProperties properties, final ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * Initiate a CIBA authentication request. Returns the {@code auth_req_id}
     * the IdP allocates for this approval.
     *
     * @throws CibaProtocolException on any non-2xx response.
     */
    public BackchannelAuthResponse initiate(final String bindingMessage) {
        final Map<String, String> form = new LinkedHashMap<>();
        form.put("scope", properties.scope());
        form.put("login_hint", properties.loginHint());
        form.put("binding_message", bindingMessage);

        final HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.backchannelAuthEndpoint()))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Authorization", basicAuth(properties.clientId(), properties.clientSecret()))
                .POST(HttpRequest.BodyPublishers.ofString(encodeForm(form)))
                .build();

        log.info(">> CIBA AUTH    POST {} (login_hint={}, binding={})",
                properties.backchannelAuthEndpoint(), properties.loginHint(), bindingMessage);

        final HttpResponse<String> response = send(request, "CIBA initiate");
        if (response.statusCode() != 200) {
            throw new CibaProtocolException(
                    "CIBA initiate failed: HTTP " + response.statusCode() + " body=" + response.body());
        }
        try {
            final JsonNode json = objectMapper.readTree(response.body());
            final String authReqId = required(json, "auth_req_id");
            final int expiresIn = json.path("expires_in").asInt(600);
            final int interval = json.path("interval").asInt((int) properties.pollInterval().toSeconds());
            log.info("<< CIBA AUTH    auth_req_id={} expires_in={}s interval={}s",
                    authReqId, expiresIn, interval);
            return new BackchannelAuthResponse(authReqId, Duration.ofSeconds(expiresIn), Duration.ofSeconds(interval));
        } catch (IOException e) {
            throw new CibaProtocolException("CIBA initiate response not parseable: " + response.body(), e);
        }
    }

    /**
     * One token-endpoint poll. The IdP returns either:
     * <ul>
     *   <li>200 with tokens — approver said yes;</li>
     *   <li>400 with {@code authorization_pending} — keep polling;</li>
     *   <li>400 with {@code slow_down} — keep polling, but increase the interval;</li>
     *   <li>400 with {@code access_denied} — approver said no;</li>
     *   <li>400 with {@code expired_token} — the IdP gave up.</li>
     * </ul>
     */
    public TokenPollResult poll(final String authReqId) {
        final Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "urn:openid:params:grant-type:ciba");
        form.put("auth_req_id", authReqId);

        final HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.tokenEndpoint()))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Authorization", basicAuth(properties.clientId(), properties.clientSecret()))
                .POST(HttpRequest.BodyPublishers.ofString(encodeForm(form)))
                .build();

        final HttpResponse<String> response = send(request, "CIBA token poll");
        try {
            final JsonNode json = objectMapper.readTree(response.body());
            if (response.statusCode() == 200) {
                final String accessToken = required(json, "access_token");
                final String idToken = json.path("id_token").asText(null);
                return TokenPollResult.granted(accessToken, idToken);
            }
            // 4xx — standard CIBA error codes
            final String errorCode = json.path("error").asText("unknown_error");
            return TokenPollResult.error(errorCode, json.path("error_description").asText(""));
        } catch (IOException e) {
            throw new CibaProtocolException(
                    "CIBA poll response not parseable: status=" + response.statusCode() + " body=" + response.body(), e);
        }
    }

    private HttpResponse<String> send(final HttpRequest request, final String label) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new CibaProtocolException(label + ": I/O error: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CibaProtocolException(label + ": interrupted", e);
        }
    }

    private static String basicAuth(final String user, final String pass) {
        final String raw = user + ":" + pass;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String encodeForm(final Map<String, String> params) {
        final StringBuilder sb = new StringBuilder();
        for (final Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
              .append('=')
              .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static String required(final JsonNode node, final String field) {
        final JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.asText().isBlank()) {
            throw new CibaProtocolException("CIBA response missing required field: " + field);
        }
        return value.asText();
    }

    public record BackchannelAuthResponse(String authReqId, Duration expiresIn, Duration interval) {
    }

    /**
     * Result of a single token poll. {@code accessToken} is non-null iff
     * {@code outcome == GRANTED}; {@code errorCode} is non-null otherwise.
     */
    public record TokenPollResult(Outcome outcome, String accessToken, String idToken, String errorCode, String errorDescription) {

        public enum Outcome { GRANTED, PENDING, SLOW_DOWN, DENIED, EXPIRED, UNKNOWN_ERROR }

        public static TokenPollResult granted(final String accessToken, final String idToken) {
            return new TokenPollResult(Outcome.GRANTED, accessToken, idToken, null, null);
        }

        public static TokenPollResult error(final String code, final String description) {
            final Outcome o = switch (code) {
                case "authorization_pending" -> Outcome.PENDING;
                case "slow_down" -> Outcome.SLOW_DOWN;
                case "access_denied" -> Outcome.DENIED;
                case "expired_token" -> Outcome.EXPIRED;
                default -> Outcome.UNKNOWN_ERROR;
            };
            return new TokenPollResult(o, null, null, code, description);
        }
    }
}
