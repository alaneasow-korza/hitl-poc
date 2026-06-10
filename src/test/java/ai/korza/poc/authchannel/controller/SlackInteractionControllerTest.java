package ai.korza.poc.authchannel.controller;

import ai.korza.poc.authchannel.dto.DecisionStatus;
import ai.korza.poc.authchannel.dto.KeycloakChannelRequest;
import ai.korza.poc.authchannel.notification.SlackProperties;
import ai.korza.poc.authchannel.notification.SlackSignatureVerifier;
import ai.korza.poc.authchannel.service.KeycloakCallbackClient;
import ai.korza.poc.authchannel.service.PendingDecisions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc tests for the Slack interactivity endpoint. Each test covers a
 * specific path in the security/business logic — signature, allow-list,
 * decision mapping, pending-state lookup.
 */
class SlackInteractionControllerTest {

    private static final String SIGNING_SECRET = "test-slack-signing-secret";
    private static final String APPROVER = "U0TEST";
    private static final String STRANGER = "U999BAD";
    private static final Instant FIXED_NOW = Instant.parse("2026-06-11T12:00:00Z");

    private PendingDecisions pendingDecisions;
    private KeycloakCallbackClient callbackClient;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        final SlackProperties properties = new SlackProperties(
                true,
                "xoxb-test",
                SIGNING_SECRET,
                APPROVER,
                List.of(APPROVER),
                Duration.ofMinutes(5),
                Boolean.TRUE
        );
        final Clock fixed = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        final SlackSignatureVerifier verifier = new SlackSignatureVerifier(properties, fixed);

        pendingDecisions = new PendingDecisions(fixed);
        callbackClient = mock(KeycloakCallbackClient.class);

        final SlackInteractionController controller = new SlackInteractionController(
                verifier, properties, pendingDecisions, callbackClient, objectMapper);

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void interact_approvesPending_andCallsKeycloakWithSucceed() throws Exception {
        final UUID id = seedPending("the-bearer");
        final String body = encodedPayload(buildPayloadJson(APPROVER, "approve", id.toString()));
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", sign(ts, body))
                        .header("X-Slack-Request-Timestamp", ts)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response_type").value("in_channel"))
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString("approved")));

        verify(callbackClient).deliver(eq("the-bearer"), eq(DecisionStatus.SUCCEED));
        assertThat(pendingDecisions.peek(id)).isEmpty();
    }

    @Test
    void interact_declinePath_mapsToCancelled() throws Exception {
        final UUID id = seedPending("bearer-2");
        final String body = encodedPayload(buildPayloadJson(APPROVER, "decline", id.toString()));
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", sign(ts, body))
                        .header("X-Slack-Request-Timestamp", ts)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isOk());

        verify(callbackClient).deliver(eq("bearer-2"), eq(DecisionStatus.CANCELLED));
    }

    @Test
    void interact_rejectsBadSignatureWith401_neverCallsKeycloak() throws Exception {
        final UUID id = seedPending("safe-bearer");
        final String body = encodedPayload(buildPayloadJson(APPROVER, "approve", id.toString()));
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", "v0=" + "0".repeat(64))
                        .header("X-Slack-Request-Timestamp", ts)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_signature"));

        verify(callbackClient, never()).deliver(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        // The pending decision must still be intact for the legitimate approver to click.
        assertThat(pendingDecisions.peek(id)).isPresent();
    }

    @Test
    void interact_rejectsReplayWith401() throws Exception {
        final UUID id = seedPending("bearer");
        final String body = encodedPayload(buildPayloadJson(APPROVER, "approve", id.toString()));
        final String oldTs = String.valueOf(FIXED_NOW.minus(Duration.ofMinutes(10)).getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", sign(oldTs, body))
                        .header("X-Slack-Request-Timestamp", oldTs)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isUnauthorized());

        verify(callbackClient, never()).deliver(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void interact_rejectsClickFromUserNotInAllowList() throws Exception {
        final UUID id = seedPending("bearer");
        final String body = encodedPayload(buildPayloadJson(STRANGER, "approve", id.toString()));
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", sign(ts, body))
                        .header("X-Slack-Request-Timestamp", ts)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response_type").value("ephemeral"))
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString("not authorised")));

        verify(callbackClient, never()).deliver(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        // Approver allow-list refusal must NOT consume the pending — a legitimate
        // approver could still click after.
        assertThat(pendingDecisions.peek(id)).isPresent();
    }

    @Test
    void interact_returnsEphemeralWhenPendingAlreadyConsumed() throws Exception {
        final UUID id = UUID.randomUUID();  // never registered
        final String body = encodedPayload(buildPayloadJson(APPROVER, "approve", id.toString()));
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", sign(ts, body))
                        .header("X-Slack-Request-Timestamp", ts)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString("already been resolved")));

        verify(callbackClient, never()).deliver(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void interact_rejectsUnknownAction() throws Exception {
        final UUID id = seedPending("bearer");
        final String body = encodedPayload(buildPayloadJson(APPROVER, "snooze", id.toString()));
        final String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        mockMvc.perform(post("/authentication-channel/slack/interact")
                        .header("X-Slack-Signature", sign(ts, body))
                        .header("X-Slack-Request-Timestamp", ts)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    // ---------- helpers ----------

    private UUID seedPending(final String bearer) {
        final KeycloakChannelRequest req = new KeycloakChannelRequest(
                "approver@rsa.dev", "openid", "approve_test", false, java.util.Map.of());
        return pendingDecisions.register(req, bearer);
    }

    private static String buildPayloadJson(final String userId, final String actionId, final String pendingId) {
        return """
                {"user":{"id":"%s"},"actions":[{"action_id":"%s","value":"%s"}]}
                """.formatted(userId, actionId, pendingId).trim();
    }

    private static String encodedPayload(final String json) {
        return "payload=" + URLEncoder.encode(json, StandardCharsets.UTF_8);
    }

    private static String sign(final String timestamp, final String body) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SIGNING_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            final byte[] hmac = mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8));
            return "v0=" + HexFormat.of().formatHex(hmac);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
