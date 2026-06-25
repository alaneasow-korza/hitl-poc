package ai.korza.poc.authchannel.controller;

import ai.korza.poc.authchannel.dto.DecisionStatus;
import ai.korza.poc.authchannel.notification.SlackProperties;
import ai.korza.poc.authchannel.notification.SlackSignatureVerifier;
import ai.korza.poc.authchannel.service.KeycloakCallbackClient;
import ai.korza.poc.authchannel.service.PendingDecisions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Receives button clicks from Slack interactivity. Thin controller:
 *
 * <ol>
 *   <li>Verifies the request signature via {@link SlackSignatureVerifier}.</li>
 *   <li>Parses the URL-encoded {@code payload=...} body into a {@link JsonNode}.</li>
 *   <li>Enforces the approver allow-list.</li>
 *   <li>Consumes the pending decision and delivers SUCCEED/CANCELLED via
 *       {@link KeycloakCallbackClient}.</li>
 *   <li>Returns a Slack message-update so the original DM shows the resolved state.</li>
 * </ol>
 *
 * <p>Why we accept {@code application/x-www-form-urlencoded} but read the
 * <strong>raw body string</strong>: Slack's signature is computed over the
 * exact bytes they sent, so the framework must not parse/re-encode the body
 * before we verify. Spring will hand us the raw form-encoded string as
 * {@code @RequestBody String} when the consumes type matches.
 */
@RestController
@RequestMapping("/authentication-channel/slack")
@ConditionalOnProperty(prefix = "rsa.hitl.authchannel.slack", name = "enabled", havingValue = "true")
public class SlackInteractionController {

    private static final Logger log = LoggerFactory.getLogger(SlackInteractionController.class);

    private final SlackSignatureVerifier verifier;
    private final SlackProperties properties;
    private final PendingDecisions pending;
    private final KeycloakCallbackClient callbackClient;
    private final ObjectMapper objectMapper;
    // One-shot dump of a failed body to disk for offline analysis. Used only
    // while diagnosing the initial Slack integration; remove once green.
    private final AtomicBoolean dumpedOnce = new AtomicBoolean(false);

    public SlackInteractionController(final SlackSignatureVerifier verifier,
                                      final SlackProperties properties,
                                      final PendingDecisions pending,
                                      final KeycloakCallbackClient callbackClient,
                                      final ObjectMapper objectMapper) {
        this.verifier = verifier;
        this.properties = properties;
        this.pending = pending;
        this.callbackClient = callbackClient;
        this.objectMapper = objectMapper;
    }

    // Read the raw body from HttpServletRequest directly — NOT via @RequestBody.
    //
    // Why: when Content-Type is application/x-www-form-urlencoded and method
    // is POST, Spring's ServletServerHttpRequest.getBody() re-builds the body
    // from request.getParameterMap() instead of reading the input stream. The
    // re-built bytes are not byte-identical to what Slack signed (we
    // measured an 8-byte loss vs ngrok's captured body), so HMAC fails.
    //
    // SlackRawBodyFilter caches the raw bytes during filter execution; reading
    // request.getInputStream() here returns those cached bytes, bypassing
    // Spring's form-special-casing entirely.
    @PostMapping(value = "/interact", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> interact(
            final HttpServletRequest request,
            @RequestHeader(name = "X-Slack-Signature", required = false) final String signature,
            @RequestHeader(name = "X-Slack-Request-Timestamp", required = false) final String timestamp)
            throws IOException {

        final byte[] rawBytes;
        try (var in = request.getInputStream()) {
            rawBytes = in.readAllBytes();
        }
        final String rawBody = new String(rawBytes, StandardCharsets.UTF_8);

        if (!verifier.verify(timestamp, signature, rawBody)) {
            if (dumpedOnce.compareAndSet(false, true)) {
                final Path file = Path.of("/tmp/slack-mismatch-body.bin");
                try {
                    Files.write(file, rawBytes);
                    log.warn("Dumped first failed body to {} ({} bytes) for offline analysis",
                            file, rawBytes.length);
                } catch (IOException e) {
                    log.warn("Could not dump failed body: {}", e.getMessage());
                }
            }
            // Extract Slack identifiers from the payload (no signature trust)
            // so we can tell if the request actually came from the app whose
            // secret we have. Useful when multiple apps coexist in a workspace.
            final JsonNode probe = parsePayload(rawBody);
            final String apiAppId = probe == null ? "?" : probe.path("api_app_id").asText("?");
            final String teamId = probe == null ? "?" : probe.path("team").path("id").asText("?");
            log.warn("Slack interaction rejected: signature verification failed "
                            + "(bodyLen={} api_app_id={} team_id={} bodyHexPreview={})",
                    rawBytes.length, apiAppId, teamId, hexPreview(rawBytes));
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "invalid_signature"));
        }

        final JsonNode payload = parsePayload(rawBody);
        if (payload == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "malformed_payload"));
        }

        final String slackUserId = payload.path("user").path("id").asText("");
        if (!properties.allowedApproverIds().contains(slackUserId)) {
            log.warn("Slack interaction rejected: user {} not in approver allow-list", slackUserId);
            return ResponseEntity.ok(Map.of(
                    "response_type", "ephemeral",
                    "replace_original", false,
                    "text", "You are not authorised to act on this approval."));
        }

        final JsonNode action = payload.path("actions").path(0);
        final String actionId = action.path("action_id").asText("");
        final String pendingIdStr = action.path("value").asText("");
        final UUID pendingId;
        try {
            pendingId = UUID.fromString(pendingIdStr);
        } catch (IllegalArgumentException e) {
            log.warn("Slack interaction rejected: bad pending UUID '{}'", pendingIdStr);
            return ResponseEntity.badRequest().body(Map.of("error", "bad_pending_id"));
        }

        final DecisionStatus status = switch (actionId) {
            case "approve" -> DecisionStatus.SUCCEED;
            case "decline" -> DecisionStatus.CANCELLED;
            default -> null;
        };
        if (status == null) {
            log.warn("Slack interaction rejected: unknown action_id '{}'", actionId);
            return ResponseEntity.badRequest().body(Map.of("error", "unknown_action"));
        }

        final PendingDecisions.Pending p = pending.consume(pendingId).orElse(null);
        if (p == null) {
            log.warn("Slack interaction: pending {} already resolved or unknown", pendingId);
            return ResponseEntity.ok(Map.of(
                    "response_type", "ephemeral",
                    "replace_original", false,
                    "text", "This approval has already been resolved or expired."));
        }

        callbackClient.deliver(p.keycloakBearerToken(), status);
        log.info("<< SLACK CLICK  user={} decision={} pending={}", slackUserId, status, pendingId);

        return ResponseEntity.ok(buildReplacement(status, slackUserId, p.request().bindingMessage()));
    }

    private JsonNode parsePayload(final String rawBody) {
        // Slack posts as application/x-www-form-urlencoded with a single
        // payload=<urlencoded-json> field.
        final String prefix = "payload=";
        if (!rawBody.startsWith(prefix)) {
            log.warn("Slack interaction: body did not start with 'payload='");
            return null;
        }
        final String json = URLDecoder.decode(rawBody.substring(prefix.length()), StandardCharsets.UTF_8);
        try {
            return objectMapper.readTree(json);
        } catch (IOException e) {
            log.warn("Slack interaction: payload not parseable as JSON: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Helper for the signature-mismatch diagnostic log. Returns a short hex
     * preview of the raw body so we can compare what Spring delivered against
     * what Slack signed without flooding logs with the full body.
     */
    private static String hexPreview(final byte[] bytes) {
        if (bytes == null) return "(null)";
        final int n = Math.min(32, bytes.length);
        final byte[] head = new byte[n];
        System.arraycopy(bytes, 0, head, 0, n);
        return HexFormat.of().formatHex(head);
    }

    private static Map<String, Object> buildReplacement(final DecisionStatus status,
                                                        final String slackUserId,
                                                        final String binding) {
        final String emoji = status == DecisionStatus.SUCCEED ? "✅" : "❌";
        final String verb = status == DecisionStatus.SUCCEED ? "approved" : "declined";
        return Map.of(
                "response_type", "in_channel",
                "replace_original", true,
                "text", "%s `%s` was %s by <@%s>".formatted(emoji, binding, verb, slackUserId)
        );
    }
}
