package ai.korza.poc.gateway.config;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpServerTransportProviderBase;
import io.modelcontextprotocol.spec.ProtocolVersions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Stdio transport overrides for the gateway-stdio profile.
 *
 * <p>The MCP Java SDK 2.0.0-M3 ships {@link StdioServerTransportProvider} with a
 * {@code protocolVersions()} default of just {@code [MCP_2024_11_05]} — the
 * original MCP spec, predating elicitation. Spring AI's autoconfig instantiates
 * that default unmodified, which means a stdio MCP client (e.g. Claude Desktop)
 * negotiates the session down to 2024-11-05 and may strip elicitation from its
 * declared client capabilities.
 *
 * <p>This config overrides Spring AI's {@code stdioServerTransport} bean
 * (declared with {@code @ConditionalOnMissingBean}, so our bean wins) with a
 * subclass that advertises <strong>all four</strong> protocol versions the SDK
 * defines, latest first — so the negotiated version is the freshest the client
 * also supports, which includes elicitation.
 *
 * <p>Only active under the {@code gateway-stdio} profile, so HTTP gateway
 * builds are unaffected.
 */
@Configuration
@Profile("gateway-stdio")
public class StdioTransportConfig {

    @Bean
    public McpServerTransportProviderBase stdioServerTransport(
            @Qualifier("mcpServerJsonMapper") final JsonMapper mcpServerJsonMapper) {

        return new StdioServerTransportProvider(new JacksonMcpJsonMapper(mcpServerJsonMapper)) {
            @Override
            public List<String> protocolVersions() {
                // Order matters: the SDK picks the latest supported by both sides.
                // Newest first ⇒ newest negotiated version when the client also
                // supports it, falling back gracefully to whichever older one
                // matches.
                return List.of(
                        ProtocolVersions.MCP_2025_11_25,
                        ProtocolVersions.MCP_2025_06_18,
                        ProtocolVersions.MCP_2025_03_26,
                        ProtocolVersions.MCP_2024_11_05);
            }
        };
    }
}
