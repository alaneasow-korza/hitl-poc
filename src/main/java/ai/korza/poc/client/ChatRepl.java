package ai.korza.poc.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.util.List;

@Component
public class ChatRepl implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(ChatRepl.class);
    private static final List<String> EXIT_WORDS = List.of("exit", "quit");

    private final ChatClient chatClient;
    private final BufferedReader reader;

    public ChatRepl(final ChatClient chatClient, final BufferedReader terminalReader) {
        this.chatClient = chatClient;
        this.reader = terminalReader;
    }

    @Override
    public void run(final String... args) throws Exception {
        printBanner();
        while (true) {
            System.out.print("\nyou> ");
            System.out.flush();
            final String line = reader.readLine();
            if (line == null) {
                System.out.println();
                return;
            }
            final String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (EXIT_WORDS.contains(trimmed.toLowerCase())) {
                return;
            }
            streamReply(trimmed);
        }
    }

    private void streamReply(final String userMessage) {
        System.out.print("bot> ");
        System.out.flush();
        try {
            chatClient.prompt(userMessage)
                    .stream()
                    .content()
                    .doOnNext(token -> {
                        System.out.print(token);
                        System.out.flush();
                    })
                    .blockLast();
            System.out.println();
        } catch (RuntimeException e) {
            log.error("Chat call failed", e);
            System.out.println("[error: " + e.getMessage() + "]");
        }
    }

    private static void printBanner() {
        System.out.println();
        System.out.println("RSA-HITL chat ready. Ask anything — math questions will hit the MCP calculator tools.");
        System.out.println("Tools flagged FORM in agents-and-tools.json will pause for an approval prompt here.");
        System.out.println("Type 'exit' (or Ctrl-D) to quit.");
    }
}
