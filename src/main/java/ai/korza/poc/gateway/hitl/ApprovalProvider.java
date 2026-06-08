package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.common.ElicitationMethod;
import io.modelcontextprotocol.server.McpSyncServerExchange;

/**
 * Strategy port (DIP/OCP) for obtaining an approval via a single technique
 * (FORM / URL / BACKCHANNEL / CIBA). Each impl declares which method it
 * implements; the {@link HitlOrchestrator} picks one based on the policy.
 *
 * <p>The {@link McpSyncServerExchange} parameter is the MCP session bridge —
 * FORM and URL providers use it to call {@code elicitation/create}. CIBA will
 * not need it; when CIBA arrives we'll either thread it through as nullable or
 * split the port. Keeping it on the signature for now is YAGNI-honest for the
 * three MCP-based techniques.
 */
public interface ApprovalProvider {

    ElicitationMethod method();

    ApprovalOutcome request(ApprovalContext context, McpSyncServerExchange exchange);
}
