package ai.korza.poc.gateway.controller;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalDecision;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.gateway.exception.ResourceNotFoundException;
import ai.korza.poc.gateway.hitl.PendingApprovals;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Browser-facing endpoints for URL-mode HITL approvals.
 *
 * <p>Thin: validates the path/form params, delegates to
 * {@link PendingApprovals} for state changes, returns minimal inline HTML.
 * Unknown ids throw {@link ResourceNotFoundException} which the
 * {@code GlobalExceptionHandler} maps to a 404 {@code ApiError}.
 */
@RestController
@RequestMapping("/approve")
public class ApprovalController {

    private final PendingApprovals pendingApprovals;

    public ApprovalController(final PendingApprovals pendingApprovals) {
        this.pendingApprovals = pendingApprovals;
    }

    @GetMapping(value = "/{elicitationId}", produces = MediaType.TEXT_HTML_VALUE)
    public String showApprovalPage(@PathVariable("elicitationId") final UUID elicitationId) {
        final ApprovalContext context = pendingApprovals.peek(elicitationId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No pending approval for " + elicitationId
                                + " (already resolved, expired, or never registered)"));
        return renderForm(elicitationId, context);
    }

    @PostMapping(value = "/{elicitationId}", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_HTML_VALUE)
    public String submitApproval(@PathVariable("elicitationId") final UUID elicitationId,
                                 @RequestParam("action") final String rawAction,
                                 @RequestParam(name = "reason", required = false) final String reason) {
        final ApprovalDecision decision = parseAction(rawAction);
        final Map<String, Object> evidence = buildEvidence(reason, decision);

        final boolean resolved = pendingApprovals.resolve(elicitationId, new ApprovalOutcome(decision, evidence));
        if (!resolved) {
            throw new ResourceNotFoundException(
                    "No pending approval for " + elicitationId
                            + " (already resolved, expired, or never registered)");
        }
        return renderResult(elicitationId, decision, reason);
    }

    private static ApprovalDecision parseAction(final String rawAction) {
        final String normalized = rawAction == null ? "" : rawAction.trim().toLowerCase();
        return switch (normalized) {
            case "approve", "grant", "accept" -> ApprovalDecision.GRANTED;
            case "decline", "reject" -> ApprovalDecision.DECLINED;
            case "cancel" -> ApprovalDecision.CANCELLED;
            default -> throw new IllegalArgumentException(
                    "action must be one of: approve, decline, cancel — was: " + rawAction);
        };
    }

    private static Map<String, Object> buildEvidence(final String reason, final ApprovalDecision decision) {
        final Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("via", "url");
        if (reason != null && !reason.isBlank()) {
            evidence.put("reason", reason.trim());
        }
        evidence.put("decisionMode", decision.name().toLowerCase());
        return evidence;
    }

    private static String renderForm(final UUID elicitationId, final ApprovalContext context) {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <title>Approve %s</title>
                  <style>
                    body { font-family: -apple-system, system-ui, sans-serif; max-width: 560px; margin: 4rem auto; padding: 0 1rem; }
                    .card { border: 1px solid #ddd; border-radius: 8px; padding: 1.5rem; }
                    h1 { margin-top: 0; font-size: 1.3rem; }
                    dl { margin: 0 0 1rem 0; }
                    dt { font-weight: 600; color: #555; }
                    dd { margin: 0 0 0.6rem 0; font-family: ui-monospace, monospace; }
                    textarea { width: 100%%; min-height: 4rem; padding: 0.4rem; font: inherit; }
                    .actions { margin-top: 1rem; display: flex; gap: 0.6rem; }
                    button { padding: 0.5rem 0.9rem; font: inherit; border-radius: 6px; border: 1px solid #888; cursor: pointer; }
                    .approve { background: #16a34a; color: white; border-color: #16a34a; }
                    .decline { background: #dc2626; color: white; border-color: #dc2626; }
                    .cancel  { background: #e5e7eb; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>Approval requested</h1>
                    <dl>
                      <dt>Agent</dt><dd>%s</dd>
                      <dt>Tool</dt><dd>%s</dd>
                      <dt>Arguments</dt><dd>%s</dd>
                      <dt>Elicitation ID</dt><dd>%s</dd>
                    </dl>
                    <form method="POST" action="/approve/%s">
                      <label for="reason">Reason (optional, recorded in audit)</label>
                      <textarea id="reason" name="reason" placeholder="Briefly explain why this is or isn't OK."></textarea>
                      <div class="actions">
                        <button class="approve" type="submit" name="action" value="approve">Approve</button>
                        <button class="decline" type="submit" name="action" value="decline">Decline</button>
                        <button class="cancel"  type="submit" name="action" value="cancel">Cancel</button>
                      </div>
                    </form>
                  </div>
                </body>
                </html>
                """.formatted(
                        escape(context.toolName()),
                        escape(context.agentId()),
                        escape(context.toolName()),
                        escape(String.valueOf(context.arguments())),
                        elicitationId,
                        elicitationId);
    }

    private static String renderResult(final UUID elicitationId, final ApprovalDecision decision, final String reason) {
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
                    <p>Elicitation <code>%s</code> resolved.</p>
                    %s
                    <p>You can close this tab. The original tool call will resume.</p>
                  </div>
                </body>
                </html>
                """.formatted(
                        decision.name(),
                        decision.name(),
                        elicitationId,
                        (reason == null || reason.isBlank()) ? "" : "<p>Reason: " + escape(reason) + "</p>");
    }

    private static String escape(final String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
