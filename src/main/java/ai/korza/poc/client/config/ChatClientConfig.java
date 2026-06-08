package ai.korza.poc.client.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ChatClientConfig {

    private static final String SYSTEM_PROMPT = """
            You are connected to a calculator agent over MCP. Several tools are
            available — read each tool's description and call the one whose purpose
            matches what the user is asking for. Examples (non-exhaustive):

              - Arithmetic on integers (add / subtract / multiply / divide) →
                call the corresponding calculator_* tool.
              - Anything about clearing, wiping, resetting, erasing, purging, or
                forgetting the calculator's history / log / past calculations →
                call calculator_delete_history.

            Always prefer calling a tool over guessing the answer yourself when a
            tool's purpose matches the user's intent. Some tools require an
            approval dialog before they run — do not retry on an explicit decline
            or cancel; instead tell the user the operation was declined.

            For purely conversational input that doesn't map to any tool's
            purpose, just answer directly.

            When you call a tool, do not show the raw JSON — incorporate the
            result into a short natural-language answer.
            """;

    @Bean
    public ChatClient chatClient(
            final ChatClient.Builder builder,
            final ToolCallbackProvider mcpToolCallbacks) {
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultTools(spec -> spec.callbacks(mcpToolCallbacks))
                .build();
    }
}
