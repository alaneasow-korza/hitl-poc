package ai.korza.poc.authchannel.controller;

import ai.korza.poc.authchannel.config.AuthChannelProperties;
import ai.korza.poc.authchannel.dto.DecisionStatus;
import ai.korza.poc.authchannel.exception.GlobalExceptionHandler;
import ai.korza.poc.authchannel.notification.NotificationChannel;
import ai.korza.poc.authchannel.service.KeycloakCallbackClient;
import ai.korza.poc.authchannel.service.PendingDecisions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc tests for the Keycloak-facing endpoints on the auth-channel app.
 *
 * <p>Pins the behaviour that surfaced as bugs against the live Keycloak:
 * <ul>
 *   <li>Keycloak's {@code HttpAuthenticationChannelProvider} (verified via
 *       bytecode in v26.6.3) accepts <strong>only HTTP 201 Created</strong>
 *       from the channel — 200 OK is rejected with 503 to the CIBA client.</li>
 *   <li>Missing / malformed bearer headers are mapped through
 *       {@link GlobalExceptionHandler} to a structured {@link
 *       ai.korza.poc.authchannel.exception.ApiError} 400.</li>
 * </ul>
 */
class AuthChannelControllerTest {

    private PendingDecisions pendingDecisions;
    private KeycloakCallbackClient callbackClient;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        pendingDecisions = new PendingDecisions(Clock.systemUTC());
        callbackClient = mock(KeycloakCallbackClient.class);
        final AuthChannelProperties properties = new AuthChannelProperties(
                "http://localhost:9090/realms/rsa-hitl",
                "http://localhost:9091"
        );
        final NotificationChannel noopChannel = req -> { /* test fixture */ };
        final AuthChannelController controller =
                new AuthChannelController(pendingDecisions, callbackClient, properties, noopChannel);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(Clock.systemUTC()))
                .build();
    }

    @Test
    void receive_returns201Created_notOk_perKeycloakHttpChannelContract() throws Exception {
        final String body = objectMapper.writeValueAsString(Map.of(
                "login_hint", "approver@rsa.dev",
                "scope", "openid",
                "binding_message", "approve_calculator_export_audit_log",
                "consent_required", false
        ));

        mockMvc.perform(post("/authentication-channel")
                        .header("Authorization", "Bearer kc-channel-token-abc")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    @Test
    void receive_registersPendingDecisionWithBearerToken() throws Exception {
        final String body = objectMapper.writeValueAsString(Map.of(
                "login_hint", "approver@rsa.dev",
                "binding_message", "approve_x"
        ));

        final MvcResult result = mockMvc.perform(post("/authentication-channel")
                        .header("Authorization", "Bearer kc-channel-token-xyz")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        // PendingDecisions should now hold exactly one entry; the bearer token
        // must round-trip so we can echo it on the callback.
        @SuppressWarnings("unchecked")
        final Map<String, Object> response = objectMapper.readValue(
                result.getResponse().getContentAsString(), Map.class);
        assertThat(response).containsKey("approvalUrl");

        // Extract the UUID from the URL we returned, then peek the registry.
        final String url = (String) response.get("approvalUrl");
        final UUID id = UUID.fromString(url.substring(url.lastIndexOf('/') + 1));
        final PendingDecisions.Pending pending = pendingDecisions.peek(id).orElseThrow();
        assertThat(pending.keycloakBearerToken()).isEqualTo("kc-channel-token-xyz");
        assertThat(pending.request().bindingMessage()).isEqualTo("approve_x");
    }

    @Test
    void receive_rejectsMissingAuthorizationHeader() throws Exception {
        final String body = objectMapper.writeValueAsString(Map.of("binding_message", "x"));

        mockMvc.perform(post("/authentication-channel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void receive_rejectsNonBearerAuthorizationHeader() throws Exception {
        final String body = objectMapper.writeValueAsString(Map.of("binding_message", "x"));

        mockMvc.perform(post("/authentication-channel")
                        .header("Authorization", "Basic dXNlcjpwYXNz")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void approve_deliversSucceedDecisionToKeycloak() throws Exception {
        // Seed a pending decision.
        final String body = objectMapper.writeValueAsString(Map.of(
                "login_hint", "approver@rsa.dev",
                "binding_message", "approve_x"
        ));
        final MvcResult registered = mockMvc.perform(post("/authentication-channel")
                        .header("Authorization", "Bearer the-bearer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        @SuppressWarnings("unchecked")
        final Map<String, Object> response = objectMapper.readValue(
                registered.getResponse().getContentAsString(), Map.class);
        final String url = (String) response.get("approvalUrl");
        final String id = url.substring(url.lastIndexOf('/') + 1);

        // Approver clicks Approve.
        mockMvc.perform(post("/authentication-channel/approve/" + id)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("action", "approve"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));

        // KeycloakCallbackClient invoked with the original bearer + SUCCEED.
        final ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<DecisionStatus> statusCaptor = ArgumentCaptor.forClass(DecisionStatus.class);
        verify(callbackClient).deliver(tokenCaptor.capture(), statusCaptor.capture());
        assertThat(tokenCaptor.getValue()).isEqualTo("the-bearer");
        assertThat(statusCaptor.getValue()).isEqualTo(DecisionStatus.SUCCEED);

        // After consuming, the pending entry is gone.
        assertThat(pendingDecisions.peek(UUID.fromString(id))).isEmpty();
    }

    @Test
    void approve_mapsDeclineToCancelledStatus() throws Exception {
        // Seed.
        final String body = objectMapper.writeValueAsString(Map.of("binding_message", "x"));
        final MvcResult registered = mockMvc.perform(post("/authentication-channel")
                        .header("Authorization", "Bearer kc-bearer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        @SuppressWarnings("unchecked")
        final Map<String, Object> response = objectMapper.readValue(
                registered.getResponse().getContentAsString(), Map.class);
        final String url = (String) response.get("approvalUrl");
        final String id = url.substring(url.lastIndexOf('/') + 1);

        mockMvc.perform(post("/authentication-channel/approve/" + id)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("action", "decline"))
                .andExpect(status().isOk());

        verify(callbackClient).deliver(any(), ArgumentCaptor.forClass(DecisionStatus.class).capture());
        // Use explicit captor since the lambda would shadow; check via the static field
        final ArgumentCaptor<DecisionStatus> statusCaptor = ArgumentCaptor.forClass(DecisionStatus.class);
        verify(callbackClient).deliver(any(), statusCaptor.capture());
        assertThat(statusCaptor.getAllValues()).contains(DecisionStatus.CANCELLED);
    }

    @Test
    void approve_returns404ForUnknownPendingId() throws Exception {
        final String unknownId = UUID.randomUUID().toString();

        mockMvc.perform(post("/authentication-channel/approve/" + unknownId)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("action", "approve"))
                .andExpect(status().isNotFound());
    }

    @Test
    void show_returns404ForUnknownId() throws Exception {
        mockMvc.perform(get("/authentication-channel/approve/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }
}
