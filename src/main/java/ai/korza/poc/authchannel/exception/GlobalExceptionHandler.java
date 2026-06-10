package ai.korza.poc.authchannel.exception;

import ai.korza.poc.authchannel.service.KeycloakCallbackClient.KeycloakCallbackException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Clock;
import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final Clock clock;

    public GlobalExceptionHandler(final Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(final ResourceNotFoundException ex,
                                                   final HttpServletRequest req) {
        return build(HttpStatus.NOT_FOUND, "Not Found", ex.getMessage(), req);
    }

    /**
     * Browsers auto-fetch {@code /favicon.ico} on every approval page render.
     * Without a dedicated handler the catch-all below logs every fetch as
     * ERROR with a full stack trace — useless noise alongside the actual
     * APPROVAL REQUIRED banner. Match what the gateway-side handler does:
     * return a quiet 404 {@link ApiError}, no error-level log.
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleMissingRoute(final NoResourceFoundException ex,
                                                       final HttpServletRequest req) {
        return build(HttpStatus.NOT_FOUND, "Not Found", "No handler for " + req.getRequestURI(), req);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleBadRequest(final IllegalArgumentException ex,
                                                     final HttpServletRequest req) {
        return build(HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage(), req);
    }

    @ExceptionHandler(KeycloakCallbackException.class)
    public ResponseEntity<ApiError> handleCallback(final KeycloakCallbackException ex,
                                                   final HttpServletRequest req) {
        log.error("Keycloak callback failed for {}", req.getRequestURI(), ex);
        return build(HttpStatus.BAD_GATEWAY, "Bad Gateway", ex.getMessage(), req);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(final Exception ex,
                                                     final HttpServletRequest req) {
        log.error("Unhandled exception for {}", req.getRequestURI(), ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error",
                "An unexpected error occurred", req);
    }

    private ResponseEntity<ApiError> build(final HttpStatus status,
                                           final String error,
                                           final String message,
                                           final HttpServletRequest req) {
        final ApiError body = new ApiError(
                clock.instant(),
                status.value(),
                error,
                message,
                req.getRequestURI(),
                List.of()
        );
        return ResponseEntity.status(status).body(body);
    }
}
