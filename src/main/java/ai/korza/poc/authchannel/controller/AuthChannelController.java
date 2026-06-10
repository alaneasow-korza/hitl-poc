package ai.korza.poc.authchannel.controller;

import ai.korza.poc.authchannel.config.AuthChannelProperties;
import ai.korza.poc.authchannel.dto.DecisionStatus;
import ai.korza.poc.authchannel.dto.KeycloakChannelRequest;
import ai.korza.poc.authchannel.exception.ResourceNotFoundException;
import ai.korza.poc.authchannel.notification.NotificationChannel;
import ai.korza.poc.authchannel.notification.NotificationRequest;
import ai.korza.poc.authchannel.service.KeycloakCallbackClient;
import ai.korza.poc.authchannel.service.PendingDecisions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Thin controller — delegates state to {@link PendingDecisions} and protocol
 * to {@link KeycloakCallbackClient}. Three endpoints:
 *
 * <ol>
 *   <li>{@code POST /authentication-channel} — Keycloak's HTTP channel calls
 *       this when a CIBA flow is awaiting human action.</li>
 *   <li>{@code GET  /authentication-channel/approve/{id}} — the approver
 *       opens this URL in a browser; renders the binding_message.</li>
 *   <li>{@code POST /authentication-channel/approve/{id}} — form post from
 *       the page above. Posts the decision back to Keycloak.</li>
 * </ol>
 */
@RestController
@RequestMapping("/authentication-channel")
public class AuthChannelController {

    private static final Logger log = LoggerFactory.getLogger(AuthChannelController.class);

    private final PendingDecisions pending;
    private final KeycloakCallbackClient callbackClient;
    private final AuthChannelProperties properties;
    private final NotificationChannel notificationChannel;

    public AuthChannelController(final PendingDecisions pending,
                                 final KeycloakCallbackClient callbackClient,
                                 final AuthChannelProperties properties,
                                 final NotificationChannel notificationChannel) {
        this.pending = pending;
        this.callbackClient = callbackClient;
        this.properties = properties;
        this.notificationChannel = notificationChannel;
    }

    /**
     * Keycloak → auth-channel. Body is the CIBA channel payload; the
     * {@code Authorization: Bearer <token>} header authenticates the eventual
     * callback (we must echo the same token).
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> receive(
            @RequestHeader(name = "Authorization", required = false) final String authorization,
            @RequestBody final KeycloakChannelRequest request) {

        final String bearer = extractBearer(authorization);
        final UUID id = pending.register(request, bearer);

        final String approveUrl = properties.browserBaseUrl()
                + "/authentication-channel/approve/" + id;

        // Delegate user-reach to the configured NotificationChannel — could
        // be a terminal banner (BrowserOnlyChannel) or Slack DM (SlackBotChannel).
        // Failure inside a channel must not break the CIBA flow; the channel's
        // own fallback (always logging the URL) keeps the operator recoverable.
        try {
            notificationChannel.notify(
                    new NotificationRequest(id, request.bindingMessage(), request.loginHint(), approveUrl));
        } catch (RuntimeException e) {
            log.error("NotificationChannel failed for pending {} — falling back to log line: {}",
                    id, approveUrl, e);
        }

        // Keycloak's HttpAuthenticationChannelProvider explicitly checks for
        // HTTP 201 CREATED — any other 2xx (including 200 OK) is rejected and
        // surfaces as "Unexpected response from authentication device" / 503
        // to the CIBA client. Verified by disassembling
        // keycloak-services-26.6.3 (HttpAuthenticationChannelProvider line
        // 126: getstatic Response$Status.CREATED). The decision itself is
        // still delivered asynchronously via the callback POST.
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("status", "received", "approvalUrl", approveUrl));
    }

    @GetMapping(value = "/approve/{id}", produces = MediaType.TEXT_HTML_VALUE)
    public String show(@PathVariable("id") final UUID id) {
        final PendingDecisions.Pending p = pending.peek(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No pending CIBA decision for " + id
                                + " (already acted on, or never registered)"));
        return renderForm(id, p.request());
    }

    @PostMapping(value = "/approve/{id}", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> decide(@PathVariable("id") final UUID id,
                                         @RequestParam("action") final String action) {
        final DecisionStatus status = parseAction(action);
        final PendingDecisions.Pending p = pending.consume(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No pending CIBA decision for " + id
                                + " (already acted on, or never registered)"));

        callbackClient.deliver(p.keycloakBearerToken(), status);
        return ResponseEntity.status(HttpStatus.OK)
                .contentType(MediaType.TEXT_HTML)
                .body(renderResult(id, status));
    }

    private static DecisionStatus parseAction(final String raw) {
        final String n = raw == null ? "" : raw.trim().toLowerCase();
        return switch (n) {
            case "approve", "grant", "accept" -> DecisionStatus.SUCCEED;
            case "decline", "reject", "deny", "cancel" -> DecisionStatus.CANCELLED;
            default -> throw new IllegalArgumentException(
                    "action must be one of: approve, decline, cancel — was: " + raw);
        };
    }

    private static String extractBearer(final String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new IllegalArgumentException(
                    "Missing Authorization header on Keycloak channel request");
        }
        final String prefix = "Bearer ";
        if (!authorization.regionMatches(true, 0, prefix, 0, prefix.length())) {
            throw new IllegalArgumentException(
                    "Authorization header must be 'Bearer <token>'");
        }
        return authorization.substring(prefix.length()).trim();
    }

    private static String renderForm(final UUID id, final KeycloakChannelRequest req) {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <title>CIBA approval</title>
                  <style>
                    body { font-family: -apple-system, system-ui, sans-serif; max-width: 560px; margin: 4rem auto; padding: 0 1rem; }
                    .card { border: 1px solid #ddd; border-radius: 8px; padding: 1.5rem; }
                    h1 { margin-top: 0; font-size: 1.3rem; }
                    .binding { background: #fff7d6; border-left: 4px solid #f5b400; padding: 0.8rem 1rem; margin: 1rem 0; font-weight: 600; }
                    dl { margin: 0 0 1rem 0; }
                    dt { font-weight: 600; color: #555; }
                    dd { margin: 0 0 0.6rem 0; font-family: ui-monospace, monospace; }
                    .actions { margin-top: 1rem; display: flex; gap: 0.6rem; }
                    button { padding: 0.5rem 0.9rem; font: inherit; border-radius: 6px; border: 1px solid #888; cursor: pointer; }
                    .approve { background: #16a34a; color: white; border-color: #16a34a; }
                    .decline { background: #dc2626; color: white; border-color: #dc2626; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>Approval requested (CIBA)</h1>
                    <div class="binding">%s</div>
                    <dl>
                      <dt>Approver</dt><dd>%s</dd>
                      <dt>Scope</dt><dd>%s</dd>
                      <dt>Request ID</dt><dd>%s</dd>
                    </dl>
                    <form method="POST" action="/authentication-channel/approve/%s">
                      <div class="actions">
                        <button class="approve" type="submit" name="action" value="approve">Approve</button>
                        <button class="decline" type="submit" name="action" value="decline">Decline</button>
                      </div>
                    </form>
                  </div>
                </body>
                </html>
                """.formatted(
                        escape(req.bindingMessage()),
                        escape(req.loginHint()),
                        escape(req.scope()),
                        id,
                        id);
    }

    private static String renderResult(final UUID id, final DecisionStatus status) {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <title>%s</title>
                  <style>
                    body { font-family: -apple-system, system-ui, sans-serif; max-width: 480px; margin: 4rem auto; padding: 0 1rem; text-align: center; }
                    .card { border: 1px solid #ddd; border-radius: 8px; padding: 1.5rem; }
                    h1 { margin-top: 0; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>%s</h1>
                    <p>CIBA request <code>%s</code> delivered to Keycloak.</p>
                    <p>You can close this tab. The gateway will pick up the result on its next poll.</p>
                  </div>
                </body>
                </html>
                """.formatted(status.name(), status.name(), id);
    }

    private static String escape(final String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
