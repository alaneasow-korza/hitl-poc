package ai.korza.poc.gateway;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * Gateway in <strong>stdio</strong> transport mode.
 *
 * <p>Sibling of {@link GatewayApplication}: same beans, same
 * {@link ai.korza.poc.gateway.hitl.HitlOrchestrator}, same
 * {@link ai.korza.poc.gateway.tool.GatewayToolCallbackProvider}, same MCP
 * client to the calculator backend over HTTP. The only thing that differs is
 * the <em>front-face</em> transport — stdin/stdout instead of HTTP on port
 * 8080.
 *
 * <p>Stdio mode exists to let Claude Desktop builds that <em>only</em> spawn
 * stdio MCP subprocesses talk to this gateway directly, with no
 * {@code mcp-remote}-style shim in between. The shim's transport-probing
 * handshake was discarding the client's elicitation capability, breaking the
 * HITL approval flow; this entry point avoids the shim entirely. See
 * {@code gatewayRegistration.md} for the topology.
 *
 * <p><strong>stdout is reserved for MCP JSON-RPC frames.</strong> Logging is
 * routed to {@code logback-gateway-stdio.xml} which sends everything to
 * stderr / a log file. Web boot is disabled via
 * {@link WebApplicationType#NONE}; the stdio transport is selected at the
 * Spring AI auto-config layer by {@code spring.ai.mcp.server.stdio=true} in
 * {@code application-gateway-stdio.yaml}.
 */
@SpringBootApplication(scanBasePackages = {
        "ai.korza.poc.gateway",
        "ai.korza.poc.common"
})
public class GatewayStdioApplication {

    public static void main(final String[] args) {
        new SpringApplicationBuilder(GatewayStdioApplication.class)
                .web(WebApplicationType.NONE)
                .bannerMode(org.springframework.boot.Banner.Mode.OFF)
                .run(args);
    }
}
