package ai.korza.poc.gateway.tool;

import ai.korza.poc.common.ApprovalDecision;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.gateway.hitl.HitlOrchestrator;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.util.JsonHelper;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * Gateway-side {@link ToolCallback} that wraps one backend tool with a HITL
 * pre-check.
 *
 * <p>Two-stage flow on every {@code tools/call}:
 * <ol>
 *   <li>Parse JSON args, look up the (agent, tool) policy via
 *       {@link HitlOrchestrator#requireApproval}. If a policy applies and the
 *       outcome is not {@link ApprovalDecision#GRANTED}, throw a
 *       {@link ToolExecutionException} — the caller sees a tool error, the
 *       backend is never touched.</li>
 *   <li>On {@code GRANTED}, forward the {@code tools/call} unchanged to the
 *       backend {@link McpSyncClient} and return its JSON-stringified result.</li>
 * </ol>
 *
 * <p>The MCP {@link McpSyncServerExchange} for the inbound (Claude Desktop /
 * REPL) session is pulled from {@link ToolContext} so the FORM/URL providers
 * can emit {@code elicitation/create} back to the caller.
 */
public class GatewayToolCallback implements ToolCallback {

    private static final Logger log = LoggerFactory.getLogger(GatewayToolCallback.class);
    private static final JsonHelper JSON = new JsonHelper();

    private final McpSyncClient backend;
    private final Tool tool;
    private final HitlOrchestrator hitl;

    public GatewayToolCallback(final McpSyncClient backend,
                               final Tool tool,
                               final HitlOrchestrator hitl) {
        this.backend = backend;
        this.tool = tool;
        this.hitl = hitl;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return McpToolUtils.createToolDefinition(this.tool.name(), this.tool);
    }

    @Override
    public String call(final String toolCallInput) {
        return call(toolCallInput, null);
    }

    @Override
    public String call(final String toolCallInput, final @Nullable ToolContext toolContext) {
        final String rawInput = StringUtils.hasText(toolCallInput) ? toolCallInput : "{}";
        final Map<String, Object> arguments = JSON.fromJsonToMap(rawInput);

        final McpSyncServerExchange exchange = toolContext == null
                ? null
                : McpToolUtils.getMcpExchange(toolContext).orElse(null);

        final ApprovalOutcome outcome = hitl.requireApproval(this.tool.name(), arguments, exchange);
        if (outcome.decision() != ApprovalDecision.GRANTED) {
            log.warn("Gateway gated {} -> {} (evidence={})",
                    this.tool.name(), outcome.decision(), outcome.evidence());
            throw new ToolExecutionException(getToolDefinition(),
                    new IllegalStateException(this.tool.name() + " rejected by HITL gate: "
                            + outcome.decision().name().toLowerCase()));
        }

        log.info("Gateway forwarding {} to backend (arguments={})", this.tool.name(), arguments);
        final CallToolResult response;
        try {
            response = backend.callTool(CallToolRequest.builder(this.tool.name())
                    .arguments(arguments)
                    .build());
        } catch (RuntimeException ex) {
            log.error("Backend call failed for tool {}", this.tool.name(), ex);
            throw new ToolExecutionException(getToolDefinition(), ex);
        }

        if (Boolean.TRUE.equals(response.isError())) {
            log.warn("Backend reported error for {}: {}", this.tool.name(), response.content());
            throw new ToolExecutionException(getToolDefinition(),
                    new IllegalStateException("Backend error: " + response.content()));
        }
        return JSON.toJson(response.content());
    }
}
