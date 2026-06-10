package ai.korza.poc.authchannel.notification;

import java.util.UUID;

/**
 * Technique-agnostic payload for {@link NotificationChannel#notify}.
 *
 * @param pendingId      Local UUID for the pending CIBA decision — appears in
 *                       the approval URL and (for Slack) the action button
 *                       payload.
 * @param bindingMessage The Keycloak-validated binding from the CIBA request
 *                       (sanitised, max 50 chars, {@code [a-zA-Z0-9_.-]}).
 *                       This is the *identifier* shown to the human.
 * @param loginHint      The user the CIBA flow names — typically an email.
 * @param approvalUrl    Browser-clickable URL on the auth-channel app.
 */
public record NotificationRequest(
        UUID pendingId,
        String bindingMessage,
        String loginHint,
        String approvalUrl
) {
}
