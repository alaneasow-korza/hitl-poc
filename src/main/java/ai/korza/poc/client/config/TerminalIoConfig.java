package ai.korza.poc.client.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

@Configuration
public class TerminalIoConfig {

    /**
     * Single application-scoped {@link BufferedReader} on stdin, shared by the
     * REPL and the elicitation handler. They never read concurrently — the
     * REPL is blocked inside {@code chatClient.stream().blockLast()} while the
     * MCP elicitation handler runs — so one buffered reader avoids double
     * buffering and dropped input.
     */
    @Bean
    public BufferedReader terminalReader() {
        return new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    }
}
