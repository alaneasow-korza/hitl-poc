package ai.korza.poc.authchannel.notification;

/**
 * Strategy port (DIP/OCP) for delivering an approval request to a human.
 *
 * <p>One impl exists at a time — picked by config in {@code application-*.yaml}
 * and Spring's {@code @ConditionalOnProperty}. Implementations are free to
 * choose any delivery medium (terminal log, Slack DM, email, SMS, mobile push)
 * as long as they expose the approval URL or its equivalent to the right human.
 *
 * <p>An impl MUST be resilient: a failure inside {@link #notify} must not
 * cascade into the CIBA flow. Every impl should always log the approval URL
 * as a fallback even when its primary delivery medium succeeds, so an
 * operator can recover the link if the user-facing message gets missed.
 */
public interface NotificationChannel {

    /**
     * Surface an approval request to the configured human. Must not block
     * the calling thread on remote delivery longer than a few seconds.
     *
     * @param request all the context needed to render a meaningful prompt.
     */
    void notify(NotificationRequest request);
}
