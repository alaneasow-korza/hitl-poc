package ai.korza.poc.authchannel.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Posts a Block Kit DM with Approve / Decline buttons to the configured
 * Slack user. The button {@code value} carries the pending UUID; the
 * {@code action_id} carries {@code approve} or {@code decline}. The
 * {@link ai.korza.poc.authchannel.controller.SlackInteractionController}
 * receives the click via Slack's interactivity webhook.
 *
 * <p>Always logs the approval URL as a fallback even on success — that way
 * an operator can recover the link if the Slack message is missed or fails
 * to deliver (e.g. workspace outage, bot kicked from the channel).
 */
@Component
@ConditionalOnProperty(prefix = "rsa.hitl.authchannel.slack", name = "enabled", havingValue = "true")
public class SlackBotChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(SlackBotChannel.class);
    private static final String CHAT_POST_MESSAGE = "https://slack.com/api/chat.postMessage";

    private final SlackProperties properties;
    private final HttpClient http;
    private final ObjectMapper objectMapper;

    public SlackBotChannel(final SlackProperties properties, final ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public void notify(final NotificationRequest request) {
        // Belt-and-braces: log the URL first so an operator can act even if the
        // Slack delivery below fails.
        log.info("");
        log.info("================================================================");
        log.info(" APPROVAL REQUIRED (Slack DM dispatched)");
        log.info("   Binding   : {}", request.bindingMessage());
        log.info("   Approver  : {} -> Slack user {}",
                request.loginHint(), properties.recipientUserId());
        log.info("   Fallback  : {}", request.approvalUrl());
        log.info("================================================================");
        log.info("");

        final Map<String, Object> payload = buildPayload(request);
        final String body;
        try {
            body = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            log.error("Could not serialise Slack chat.postMessage body", e);
            return;
        }

        final HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(CHAT_POST_MESSAGE))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "Bearer " + properties.botToken())
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        try {
            final HttpResponse<String> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                log.error("Slack chat.postMessage failed: HTTP {} body={}",
                        response.statusCode(), response.body());
                return;
            }
            // Slack returns 200 even on logical errors; check the {"ok": ...} field.
            if (response.body().contains("\"ok\":false")) {
                log.error("Slack chat.postMessage logical error: {}", response.body());
                return;
            }
            log.info(">> SLACK DM     posted to {} for pending {}",
                    properties.recipientUserId(), request.pendingId());
        } catch (IOException e) {
            log.error("Slack chat.postMessage I/O failure for pending {}", request.pendingId(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Slack chat.postMessage interrupted for pending {}", request.pendingId());
        }
    }

    private Map<String, Object> buildPayload(final NotificationRequest request) {
        // Block Kit with Approve / Decline action buttons + a fallback link
        // in a context block. SlackRawBodyFilter ensures the interactivity
        // POST body reaches our HMAC verifier byte-identical to what Slack
        // signed; without that filter Spring's form-content handling drops
        // bytes and signature verification fails.
        final String pendingId = request.pendingId().toString();
        return Map.of(
                "channel", properties.recipientUserId(),
                "text", "Approval required: " + request.bindingMessage(),
                "blocks", List.of(
                        Map.of("type", "header", "text", Map.of(
                                "type", "plain_text",
                                "text", "🔔 Approval Required",
                                "emoji", true)),
                        Map.of("type", "section", "fields", List.of(
                                Map.of("type", "mrkdwn", "text", "*Binding*\n`" + request.bindingMessage() + "`"),
                                Map.of("type", "mrkdwn", "text", "*Approver*\n" + request.loginHint()))),
                        Map.of("type", "actions", "block_id", "rsa-hitl-decision", "elements", List.of(
                                Map.of(
                                        "type", "button",
                                        "action_id", "approve",
                                        "value", pendingId,
                                        "style", "primary",
                                        "text", Map.of("type", "plain_text", "text", "✅ Approve", "emoji", true)
                                ),
                                Map.of(
                                        "type", "button",
                                        "action_id", "decline",
                                        "value", pendingId,
                                        "style", "danger",
                                        "text", Map.of("type", "plain_text", "text", "❌ Decline", "emoji", true)
                                )
                        )),
                        Map.of("type", "context", "elements", List.of(
                                Map.of("type", "mrkdwn",
                                        "text", "Or open in browser: <" + request.approvalUrl() + "|approval page>")))
                )
        );
    }
}
