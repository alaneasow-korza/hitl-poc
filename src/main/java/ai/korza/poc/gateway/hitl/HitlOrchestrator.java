package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalDecision;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.common.ElicitationMethod;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Single entry point that gates a tool call on HITL policy.
 *
 * <p>Depends only on the {@link HitlPolicy} port and the set of
 * {@link ApprovalProvider} impls (DIP). Never names a concrete technique —
 * new techniques (URL, BACKCHANNEL, CIBA) plug in by being beans of the right
 * {@link ElicitationMethod} (OCP).
 *
 * <p>Stage 6 will move this from inside {@code mcp-server} into the gateway
 * unchanged; tools then go back to being HITL-unaware.
 */
@Service
public class HitlOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(HitlOrchestrator.class);

    private final HitlPolicy policy;
    private final Map<ElicitationMethod, ApprovalProvider> providers;

    public HitlOrchestrator(final HitlPolicy policy, final List<ApprovalProvider> approvalProviders) {
        this.policy = policy;
        this.providers = approvalProviders.stream()
                .collect(Collectors.toUnmodifiableMap(ApprovalProvider::method, p -> p));
        log.info("HitlOrchestrator wired with providers: {}", this.providers.keySet());
    }

    /**
     * Decide whether {@code toolName} (looked up against the manifest) may run.
     * Returns {@link ApprovalDecision#GRANTED} immediately if no policy applies.
     */
    public ApprovalOutcome requireApproval(final String toolName,
                                           final Map<String, Object> arguments,
                                           final McpSyncServerExchange exchange) {
        final String agentId = policy.agentOf(toolName)
                .orElseThrow(() -> new IllegalArgumentException("Tool not in manifest: " + toolName));

        return policy.methodFor(agentId, toolName)
                .map(method -> dispatch(method, new ApprovalContext(agentId, toolName, arguments), exchange))
                .orElseGet(() -> {
                    log.debug("No HITL policy for ({}, {}) — auto-grant", agentId, toolName);
                    return new ApprovalOutcome(ApprovalDecision.GRANTED, Map.of("source", "no-policy"));
                });
    }

    private ApprovalOutcome dispatch(final ElicitationMethod method,
                                     final ApprovalContext context,
                                     final McpSyncServerExchange exchange) {
        final ApprovalProvider provider = providers.get(method);
        if (provider == null) {
            throw new IllegalStateException(
                    "No ApprovalProvider registered for method " + method
                    + " (required by policy on tool " + context.toolName() + ")");
        }
        return provider.request(context, exchange);
    }
}
