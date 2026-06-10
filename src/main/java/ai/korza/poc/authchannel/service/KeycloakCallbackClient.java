package ai.korza.poc.authchannel.service;

import ai.korza.poc.authchannel.config.AuthChannelProperties;
import ai.korza.poc.authchannel.dto.DecisionStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Posts the human's decision back to Keycloak's CIBA callback endpoint.
 *
 * <p>Single responsibility: turn (bearer token, decision) into the right HTTP
 * call. The controller decides what the decision is; this client knows the
 * wire format.
 */
@Component
public class KeycloakCallbackClient {

    private static final Logger log = LoggerFactory.getLogger(KeycloakCallbackClient.class);

    private final AuthChannelProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient http;

    public KeycloakCallbackClient(final AuthChannelProperties properties, final ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * POST the decision to {@code /protocol/openid-connect/ext/ciba/auth/callback}.
     * Throws {@link KeycloakCallbackException} on any non-2xx response.
     */
    public void deliver(final String bearerToken, final DecisionStatus status) {
        final String body;
        try {
            body = objectMapper.writeValueAsString(Map.of("status", status.name()));
        } catch (JsonProcessingException e) {
            throw new KeycloakCallbackException("Failed to serialise CIBA callback body", e);
        }

        final HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.callbackEndpoint()))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + bearerToken)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        log.info(">> KC CALLBACK  POST {} status={}", properties.callbackEndpoint(), status);
        final HttpResponse<String> response = send(request);
        if (response.statusCode() / 100 != 2) {
            throw new KeycloakCallbackException(
                    "Keycloak callback rejected status=" + status
                            + ": HTTP " + response.statusCode() + " body=" + response.body());
        }
        log.info("<< KC CALLBACK  OK ({} bytes)", response.body().length());
    }

    private HttpResponse<String> send(final HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new KeycloakCallbackException("CIBA callback I/O error: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KeycloakCallbackException("CIBA callback interrupted", e);
        }
    }

    public static class KeycloakCallbackException extends RuntimeException {
        public KeycloakCallbackException(final String message) {
            super(message);
        }

        public KeycloakCallbackException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }
}
