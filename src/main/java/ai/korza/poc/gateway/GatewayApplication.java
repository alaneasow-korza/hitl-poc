package ai.korza.poc.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * HITL Gateway. Sits between Claude Desktop (or our terminal REPL) and the
 * backend MCP servers. Two faces:
 *
 * <ul>
 *   <li><b>MCP server</b> — Streamable HTTP on the public port (default 8080).
 *       What Claude Desktop / Inspector / the terminal client connect to.</li>
 *   <li><b>MCP client</b> — Streamable HTTP connections to one or more
 *       backend MCP servers (default: the calculator on 9001).</li>
 * </ul>
 *
 * <p>For every tools/call that arrives at the server face the gateway:
 * <ol>
 *   <li>Looks up the HITL policy for {@code (agentId, toolName)}.</li>
 *   <li>If a policy applies, dispatches to the matching
 *       {@link ai.korza.poc.gateway.hitl.ApprovalProvider}.</li>
 *   <li>On {@code GRANTED}, forwards the call to the backend; on any other
 *       outcome, returns a tool error without ever invoking the backend.</li>
 * </ol>
 *
 * <p>The backend is HITL-unaware — it just runs tools when asked.
 */
@SpringBootApplication(scanBasePackages = {
        "ai.korza.poc.gateway",
        "ai.korza.poc.common"
})
public class GatewayApplication {

    public static void main(final String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
