package ai.korza.poc.authchannel.notification;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Slack-related configuration for the auth-channel.
 *
 * <p>{@code enabled} flips whether {@link SlackBotChannel} or
 * {@link BrowserOnlyChannel} wins the {@link NotificationChannel} bean lookup.
 *
 * @param enabled              Master switch. When false, browser-only mode.
 * @param botToken             {@code xoxb-...} bot user OAuth token. Read
 *                             from env (never YAML literal). Required when
 *                             enabled.
 * @param signingSecret        App signing secret used to verify
 *                             {@code X-Slack-Signature} on incoming
 *                             interactivity POSTs. Read from env.
 * @param recipientUserId      Slack member ID (e.g. {@code U01ABC2DEF3}) to
 *                             DM. Single approver in POC; production would
 *                             resolve per-request from login_hint.
 * @param allowedApproverIds   Slack member IDs allowed to act on the buttons.
 *                             A click from anyone else gets a polite refusal.
 * @param signatureMaxAge      Max age of an incoming Slack request — anything
 *                             older is rejected to mitigate replay attacks.
 *                             Slack's own recommendation is 5 minutes.
 * @param signatureVerificationEnabled
 *                             Master switch for HMAC signature verification.
 *                             <strong>UNSAFE BYPASS</strong> when {@code false}:
 *                             every incoming click is treated as authentic,
 *                             only the allow-list of Slack user IDs gates the
 *                             decision. Used as a documented escape hatch when
 *                             a Slack workspace is in a state where its admin
 *                             UI shows a Signing Secret that doesn't match
 *                             what its server actually uses to sign — see the
 *                             README "Auth posture" section. Defaults to
 *                             {@code true}; never set to {@code false} in
 *                             production.
 */
@ConfigurationProperties(prefix = "rsa.hitl.authchannel.slack")
public record SlackProperties(
        boolean enabled,
        String botToken,
        String signingSecret,
        String recipientUserId,
        List<String> allowedApproverIds,
        Duration signatureMaxAge,
        Boolean signatureVerificationEnabled
) {

    private static final Duration DEFAULT_SIGNATURE_MAX_AGE = Duration.ofMinutes(5);

    public SlackProperties {
        if (enabled) {
            if (botToken == null || botToken.isBlank()) {
                throw new IllegalArgumentException(
                        "rsa.hitl.authchannel.slack.bot-token must be set when slack.enabled=true");
            }
            if (signingSecret == null || signingSecret.isBlank()) {
                throw new IllegalArgumentException(
                        "rsa.hitl.authchannel.slack.signing-secret must be set when slack.enabled=true");
            }
            if (recipientUserId == null || recipientUserId.isBlank()) {
                throw new IllegalArgumentException(
                        "rsa.hitl.authchannel.slack.recipient-user-id must be set when slack.enabled=true");
            }
        }
        allowedApproverIds = (allowedApproverIds == null) ? List.of() : List.copyOf(allowedApproverIds);
        signatureMaxAge = (signatureMaxAge != null && !signatureMaxAge.isNegative() && !signatureMaxAge.isZero())
                ? signatureMaxAge : DEFAULT_SIGNATURE_MAX_AGE;
        signatureVerificationEnabled =
                (signatureVerificationEnabled == null) ? Boolean.TRUE : signatureVerificationEnabled;
    }
}
