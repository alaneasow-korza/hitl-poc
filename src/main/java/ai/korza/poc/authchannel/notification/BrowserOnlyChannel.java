package ai.korza.poc.authchannel.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Fallback notification channel: just logs the approval URL with a visible
 * banner. Used when Slack (or any other push channel) is disabled.
 *
 * <p>Selected when {@code rsa.hitl.authchannel.slack.enabled} is absent or
 * {@code false}. With Slack enabled, {@code SlackBotChannel} replaces this
 * one (but SlackBotChannel also logs the URL as its own fallback).
 */
@Component
@ConditionalOnProperty(prefix = "rsa.hitl.authchannel.slack", name = "enabled",
        havingValue = "false", matchIfMissing = true)
public class BrowserOnlyChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(BrowserOnlyChannel.class);

    @Override
    public void notify(final NotificationRequest request) {
        log.info("");
        log.info("================================================================");
        log.info(" APPROVAL REQUIRED");
        log.info("   Binding   : {}", request.bindingMessage());
        log.info("   Approver  : {}", request.loginHint());
        log.info("");
        log.info("   >>> {}", request.approvalUrl());
        log.info("");
        log.info("================================================================");
        log.info("");
    }
}
