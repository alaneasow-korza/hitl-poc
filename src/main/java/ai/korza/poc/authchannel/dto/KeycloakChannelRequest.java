package ai.korza.poc.authchannel.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

/**
 * Shape of the JSON body Keycloak's HTTP authentication-channel POSTs to
 * {@code POST /authentication-channel} when a CIBA auth request needs human
 * action. Only the fields we render are typed; the rest land in
 * {@link #additionalParameters()}.
 *
 * <p>Authentication of the request itself is via the {@code Authorization:
 * Bearer <token>} header — captured separately and threaded into the decision
 * callback.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record KeycloakChannelRequest(
        @JsonProperty("login_hint") String loginHint,
        @JsonProperty("scope") String scope,
        @JsonProperty("binding_message") String bindingMessage,
        @JsonProperty("consent_required") Boolean consentRequired,
        @JsonProperty("additional_parameters") Map<String, Object> additionalParameters
) {
}
