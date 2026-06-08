package ai.korza.poc.gateway.config;

import ai.korza.poc.gateway.hitl.HitlOrchestrator;
import ai.korza.poc.gateway.tool.GatewayToolCallbackProvider;
import io.modelcontextprotocol.client.McpSyncClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.List;

@Configuration
public class GatewayMcpConfig {

    /**
     * The {@link ToolCallbackProvider} the Spring AI MCP server starter
     * registers against the {@code /mcp} endpoint. Returns tools sourced from
     * every connected backend, each wrapped in a HITL gate.
     */
    @Bean
    public ToolCallbackProvider gatewayToolCallbackProvider(
            final List<McpSyncClient> backends,
            final HitlOrchestrator hitlOrchestrator) {
        return new GatewayToolCallbackProvider(backends, hitlOrchestrator);
    }

    /**
     * Clock for the gateway's exception handler + future scheduling needs
     * (sweeper, deadlines — Stage 5).
     */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
