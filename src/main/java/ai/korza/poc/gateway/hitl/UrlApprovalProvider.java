package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalDecision;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.common.ElicitationMethod;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.ElicitRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * URL-mode approval (architecture.md §3.4 flow B1 — server-initiated redirect).
 *
 * <p>Flow:
 * <ol>
 *   <li>Allocate an {@code elicitationId} and register a pending entry in
 *       {@link PendingApprovals}.</li>
 *   <li>Send {@code elicitation/create} to the client carrying {@code mode=url},
 *       the {@code /approve/{id}} URL, and the elicitation id in
 *       {@code _meta} (MCP SDK 2.0.0-M3 doesn't model URL-mode fields on
 *       {@link ElicitRequest} natively — architecture.md §5 "lookalike"
 *       option (c) — we own the client, so smuggling via {@code _meta}
 *       works).</li>
 *   <li>Client consents (returns {@code accept} after opening the URL) or
 *       declines/cancels.</li>
 *   <li>If the client consented, wait on the pending future. The
 *       {@code ApprovalController} resolves it when the user clicks
 *       Approve / Decline in the browser; the provider's timeout expires
 *       it otherwise.</li>
 * </ol>
 *
 * <p>Mapping: {@code GRANTED} forwards the original tool call;
 * {@code DECLINED} / {@code CANCELLED} / {@code EXPIRED} are all surfaced as a
 * tool error without ever touching the backend.
 */
@Component
public class UrlApprovalProvider implements ApprovalProvider {

    private static final Logger log = LoggerFactory.getLogger(UrlApprovalProvider.class);

    private final ElicitationProperties properties;
    private final PendingApprovals pendingApprovals;
    private final String approvalBaseUrl;

    public UrlApprovalProvider(final ElicitationProperties properties,
                               final PendingApprovals pendingApprovals,
                               @Value("${rsa.hitl.approval.base-url:http://localhost:8080}") final String approvalBaseUrl) {
        this.properties = properties;
        this.pendingApprovals = pendingApprovals;
        this.approvalBaseUrl = trimTrailingSlash(approvalBaseUrl);
    }

    @Override
    public ElicitationMethod method() {
        return ElicitationMethod.URL;
    }

    @Override
    public ApprovalOutcome request(final ApprovalContext context, final McpSyncServerExchange exchange) {
        if (exchange == null) {
            throw new IllegalStateException(
                    "URL elicitation requires an MCP exchange; none was bound to the tool call");
        }

        final UUID elicitationId = UUID.randomUUID();
        final String url = approvalBaseUrl + "/approve/" + elicitationId;
        final Duration waitFor = properties.effectiveTimeout();

        log.info(">> ELICIT URL  {} ({}) id={} url={} wait={}",
                context.toolName(), context.arguments(), elicitationId, url, waitFor);

        final CompletableFuture<ApprovalOutcome> pendingFuture =
                pendingApprovals.register(elicitationId, context);

        final ElicitResult consentResult;
        try {
            consentResult = exchange.createElicitation(buildElicitRequest(context, url, elicitationId));
        } catch (RuntimeException e) {
            pendingApprovals.resolve(elicitationId,
                    new ApprovalOutcome(ApprovalDecision.EXPIRED, Map.of("reason", "elicit_send_failed")));
            log.error("URL elicitation send failed for {}", context.toolName(), e);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "elicit_send_failed", "cause", String.valueOf(e.getMessage())));
        }

        final ApprovalDecision consentDecision = mapAction(consentResult.action());
        if (consentDecision != ApprovalDecision.GRANTED) {
            // For URL mode, ACCEPT means "consented to open the URL"; DECLINE / CANCEL
            // means the client refused to even open it — short-circuit, no need to wait.
            pendingApprovals.resolve(elicitationId,
                    new ApprovalOutcome(consentDecision, Map.of("reason", "client_consent_" + consentDecision.name().toLowerCase())));
            log.info("<< ELICIT URL  {} -> {} (client refused to open URL)", context.toolName(), consentDecision);
            return new ApprovalOutcome(consentDecision,
                    Map.of("reason", "client_consent_" + consentDecision.name().toLowerCase()));
        }

        try {
            final ApprovalOutcome outcome = pendingFuture.get(waitFor.toMillis(), TimeUnit.MILLISECONDS);
            log.info("<< ELICIT URL  {} -> {} (evidence={})",
                    context.toolName(), outcome.decision(), outcome.evidence());
            return outcome;
        } catch (TimeoutException e) {
            pendingApprovals.expire(elicitationId);
            log.warn("!! ELICIT URL TIMEOUT {} after {} — returning EXPIRED", context.toolName(), waitFor);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "browser_no_action", "waitedFor", waitFor.toString()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pendingApprovals.expire(elicitationId);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED, Map.of("reason", "interrupted"));
        } catch (Exception e) {
            pendingApprovals.expire(elicitationId);
            log.error("URL elicitation wait failed for {}", context.toolName(), e);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "wait_failed", "cause", String.valueOf(e.getMessage())));
        }
    }

    private static ElicitRequest buildElicitRequest(final ApprovalContext context,
                                                    final String url,
                                                    final UUID elicitationId) {
        final Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("mode", "url");
        meta.put("url", url);
        meta.put("elicitationId", elicitationId.toString());

        return ElicitRequest
                .builder(buildPrompt(context, url), emptySchema())
                .meta(meta)
                .build();
    }

    private static String buildPrompt(final ApprovalContext context, final String url) {
        return ("Approval needed for %s with arguments %s. Open the URL below to approve in your browser:\n%s")
                .formatted(context.toolName(), context.arguments(), url);
    }

    /**
     * URL-mode elicitations don't carry a form schema — the URL itself is the
     * prompt. The SDK still requires a non-null requestedSchema, so we send a
     * minimal valid empty-object schema.
     */
    private static Map<String, Object> emptySchema() {
        return Map.of("type", "object", "properties", Map.of());
    }

    private static ApprovalDecision mapAction(final ElicitResult.Action action) {
        return switch (action) {
            case ACCEPT -> ApprovalDecision.GRANTED;
            case DECLINE -> ApprovalDecision.DECLINED;
            case CANCEL -> ApprovalDecision.CANCELLED;
        };
    }

    private static String trimTrailingSlash(final String s) {
        return (s != null && s.endsWith("/")) ? s.substring(0, s.length() - 1) : s;
    }
}
