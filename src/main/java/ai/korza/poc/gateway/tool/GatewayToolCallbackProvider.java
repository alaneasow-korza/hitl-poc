package ai.korza.poc.gateway.tool;

import ai.korza.poc.gateway.hitl.HitlOrchestrator;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.ListToolsResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * Aggregates tools from every configured backend MCP client and exposes them
 * as HITL-gated {@link ToolCallback}s for the gateway's outbound MCP server.
 *
 * <p>On construction, calls {@code tools/list} against each backend, builds
 * one {@link GatewayToolCallback} per discovered tool, and snapshots the
 * result. If a backend is unreachable at startup, the gateway degrades
 * per-connector: that backend's tools are missing from the catalogue, but
 * other backends keep working (architecture.md §6 / "failure isolation").
 *
 * <p>Tool name passthrough — backends already prefix their tools by agent
 * (e.g. {@code calculator_add}), so no rewriting is needed. The HITL policy
 * derives the agent from the tool name via {@link ai.korza.poc.gateway.hitl.HitlPolicy#agentOf(String)}.
 */
public class GatewayToolCallbackProvider implements ToolCallbackProvider {

    private static final Logger log = LoggerFactory.getLogger(GatewayToolCallbackProvider.class);

    private final ToolCallback[] callbacks;

    public GatewayToolCallbackProvider(final List<McpSyncClient> backends, final HitlOrchestrator hitl) {
        final List<ToolCallback> out = new ArrayList<>();
        for (final McpSyncClient backend : backends) {
            final String backendName = backend.getClientInfo() == null
                    ? "unknown"
                    : backend.getClientInfo().name();
            try {
                final ListToolsResult tools = backend.listTools();
                if (tools == null || tools.tools() == null || tools.tools().isEmpty()) {
                    log.warn("Backend '{}' returned no tools", backendName);
                    continue;
                }
                for (final Tool tool : tools.tools()) {
                    out.add(new GatewayToolCallback(backend, tool, hitl));
                    log.info("Gateway registered tool: {} (from backend '{}')", tool.name(), backendName);
                }
            } catch (RuntimeException ex) {
                log.warn("Skipping backend '{}' — listTools failed: {}", backendName, ex.getMessage());
            }
        }
        this.callbacks = out.toArray(ToolCallback[]::new);
        log.info("Gateway tool catalogue ready: {} tools from {} backends",
                this.callbacks.length, backends.size());
    }

    @Override
    public ToolCallback[] getToolCallbacks() {
        return this.callbacks;
    }
}
