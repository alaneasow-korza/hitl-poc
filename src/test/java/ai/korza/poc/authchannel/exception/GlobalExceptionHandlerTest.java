package ai.korza.poc.authchannel.exception;

import ai.korza.poc.authchannel.service.KeycloakCallbackClient.KeycloakCallbackException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Direct unit tests for the auth-channel's exception handler. MockMvc
 * standaloneSetup doesn't exercise the static-resource dispatcher that
 * actually throws {@link NoResourceFoundException} in production, so we
 * invoke the handler method directly.
 */
class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler handler;
    private HttpServletRequest req;

    @BeforeEach
    void setUp() {
        handler = new GlobalExceptionHandler(Clock.systemUTC());
        req = mock(HttpServletRequest.class);
    }

    @Test
    void handleMissingRoute_returns404_withRequestUriInMessage() {
        // Spring throws this on every browser /favicon.ico request when no
        // static resource is registered — must be handled quietly, not as
        // an ERROR-logged unexpected exception.
        when(req.getRequestURI()).thenReturn("/favicon.ico");
        final NoResourceFoundException ex = new NoResourceFoundException(HttpMethod.GET, "/favicon.ico", "favicon.ico");

        final ResponseEntity<ApiError> response = handler.handleMissingRoute(ex, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(404);
        assertThat(response.getBody().message()).isEqualTo("No handler for /favicon.ico");
        assertThat(response.getBody().path()).isEqualTo("/favicon.ico");
    }

    @Test
    void handleNotFound_propagatesExceptionMessage() {
        when(req.getRequestURI()).thenReturn("/authentication-channel/approve/abc");
        final ResourceNotFoundException ex = new ResourceNotFoundException("No pending CIBA decision for abc");

        final ResponseEntity<ApiError> response = handler.handleNotFound(ex, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().message()).isEqualTo("No pending CIBA decision for abc");
    }

    @Test
    void handleBadRequest_propagatesExceptionMessage() {
        when(req.getRequestURI()).thenReturn("/authentication-channel");
        final IllegalArgumentException ex = new IllegalArgumentException("Missing Authorization header");

        final ResponseEntity<ApiError> response = handler.handleBadRequest(ex, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().status()).isEqualTo(400);
        assertThat(response.getBody().message()).isEqualTo("Missing Authorization header");
    }

    @Test
    void handleCallback_returns502_forKeycloakCallbackFailure() {
        when(req.getRequestURI()).thenReturn("/authentication-channel/approve/xyz");
        final KeycloakCallbackException ex = new KeycloakCallbackException("Keycloak rejected: HTTP 401");

        final ResponseEntity<ApiError> response = handler.handleCallback(ex, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody().status()).isEqualTo(502);
    }

    @Test
    void handleUnexpected_returns500() {
        when(req.getRequestURI()).thenReturn("/anywhere");
        final RuntimeException ex = new RuntimeException("boom");

        final ResponseEntity<ApiError> response = handler.handleUnexpected(ex, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().message()).isEqualTo("An unexpected error occurred");
    }
}
