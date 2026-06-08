package ai.korza.poc.client;

import io.modelcontextprotocol.spec.McpSchema.ElicitRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult.Action;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpElicitation;
import org.springframework.stereotype.Component;

import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Renders FORM-mode elicitation requests in the terminal and turns the user's
 * y/N/cancel answer into an {@link ElicitResult}.
 *
 * <p>SRP — the handler owns the elicitation lifecycle (accept / decline /
 * cancel decision, EOF handling, error catch-all). Per-field rendering and
 * type parsing live in {@link SchemaFieldPrompter}.
 *
 * <p>The {@code clients} parameter must match the MCP client connection name
 * in {@code application-client.yaml}
 * ({@code spring.ai.mcp.client.streamable-http.connections.gateway}).
 *
 * <p>Failure handling: any unexpected exception inside the handler is caught
 * and translated to a {@code CANCEL} response, so a single bad elicitation
 * cannot tear down the MCP session — the chat loop keeps working for the next
 * message. {@code readLine() == null} (Ctrl-D mid-elicitation) is also treated
 * as {@code CANCEL}.
 */
@Component
public class TerminalElicitationHandler {

    private static final Logger log = LoggerFactory.getLogger(TerminalElicitationHandler.class);

    private final BufferedReader reader;
    private final SchemaFieldPrompter prompter;

    public TerminalElicitationHandler(final BufferedReader terminalReader,
                                      final SchemaFieldPrompter prompter) {
        this.reader = terminalReader;
        this.prompter = prompter;
    }

    @McpElicitation(clients = "gateway")
    public ElicitResult handle(final ElicitRequest request) {
        try {
            return doHandle(request);
        } catch (RuntimeException e) {
            log.error("Elicitation handler failed; replying CANCEL to keep the session alive", e);
            return ElicitResult.builder(Action.CANCEL).build();
        }
    }

    private ElicitResult doHandle(final ElicitRequest request) {
        printPrompt(request);

        // URL-mode detection — the gateway smuggles mode=url + url + elicitationId
        // via _meta because the SDK doesn't model URL-mode fields on
        // ElicitRequest natively in 2.0.0-M3 (architecture.md §5 "lookalike"
        // option c — we own the client). If we see mode=url we run a separate
        // browser-consent flow; otherwise we fall through to the FORM path.
        if (isUrlMode(request)) {
            return handleUrlMode(request);
        }

        // Walk the schema first — same UX shape as GUI MCP clients: fields,
        // then the action button at the bottom. Avoids asking for confirmation
        // twice when a schema already has a confirm-style field.
        final Map<String, Object> content = collectFields(request.requestedSchema());

        final String rawAction = readLine("\nSubmit? [Y / n=decline / c=cancel]: ");
        if (rawAction == null) {
            log.info("Elicitation cancelled — stdin EOF at action prompt");
            return ElicitResult.builder(Action.CANCEL).build();
        }
        final String action = rawAction.trim().toLowerCase();
        switch (action) {
            case "n", "no", "d", "decline" -> {
                log.info("Elicitation declined at action prompt");
                return ElicitResult.builder(Action.DECLINE).build();
            }
            case "c", "cancel" -> {
                log.info("Elicitation cancelled at action prompt");
                return ElicitResult.builder(Action.CANCEL).build();
            }
            default -> {
                // empty / "y" / "yes" / anything else → ACCEPT (Y is the default)
                log.info("Elicitation accepted with content={}", content);
                return ElicitResult.builder(Action.ACCEPT).content(content).build();
            }
        }
    }

    /**
     * URL-mode branch — the gateway is asking us to relay an out-of-band
     * approval URL. Per architecture.md §3.4 / §3.7:
     * <ul>
     *   <li>show the full URL,</li>
     *   <li>get explicit consent before opening,</li>
     *   <li>open in the system browser (not in-process),</li>
     *   <li>return ACCEPT once consent + open has happened (the OOB outcome
     *       is reported separately via the original tool call's response).</li>
     * </ul>
     */
    @SuppressWarnings("unchecked")
    private ElicitResult handleUrlMode(final ElicitRequest request) {
        final Map<String, Object> meta = request.meta() != null ? request.meta() : Map.of();
        final String url = String.valueOf(meta.get("url"));
        final String elicitationId = String.valueOf(meta.getOrDefault("elicitationId", ""));

        System.out.println();
        System.out.println("┌─ URL ELICITATION ─────────────");
        System.out.println("│ Approval requested.");
        System.out.println("│ ");
        System.out.println("│ URL: " + url);
        if (!elicitationId.isEmpty()) {
            System.out.println("│ ID : " + elicitationId);
        }
        System.out.println("└───────────────────────────────");

        final String rawAnswer = readLine("Open this URL in your default browser? [Y / n=decline / c=cancel]: ");
        if (rawAnswer == null) {
            log.info("URL elicitation cancelled — stdin EOF before consent");
            return ElicitResult.builder(Action.CANCEL).build();
        }
        final String answer = rawAnswer.trim().toLowerCase();
        switch (answer) {
            case "n", "no", "d", "decline" -> {
                log.info("URL elicitation declined — user refused to open the URL");
                return ElicitResult.builder(Action.DECLINE).build();
            }
            case "c", "cancel" -> {
                log.info("URL elicitation cancelled");
                return ElicitResult.builder(Action.CANCEL).build();
            }
            default -> {
                openInBrowser(url);
                System.out.println("Browser opened. Waiting for you to approve on the page…");
                System.out.println("(The tool call resumes once the gateway sees your decision.)");
                return ElicitResult.builder(Action.ACCEPT).build();
            }
        }
    }

    private static boolean isUrlMode(final ElicitRequest request) {
        final Map<String, Object> meta = request.meta();
        return meta != null && "url".equalsIgnoreCase(String.valueOf(meta.get("mode")));
    }

    private void openInBrowser(final String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                log.info("Opened browser for URL elicitation: {}", url);
                return;
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Desktop.browse failed for {} — falling back to manual instruction: {}", url, e.getMessage());
        }
        System.out.println();
        System.out.println("  ⚠ Could not open the browser automatically.");
        System.out.println("  Please open this URL manually:");
        System.out.println("    " + url);
        System.out.println();
    }

    private void printPrompt(final ElicitRequest request) {
        System.out.println();
        System.out.println("┌─ ELICITATION FROM MCP SERVER ─");
        System.out.println("│ " + request.message());
        System.out.println("└───────────────────────────────");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> collectFields(final Map<String, Object> schema) {
        final Object propsRaw = schema == null ? null : schema.get("properties");
        if (!(propsRaw instanceof Map<?, ?> propsMap) || propsMap.isEmpty()) {
            return Map.of();
        }
        final Set<String> required = requiredKeys(schema);

        final Map<String, Object> content = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : propsMap.entrySet()) {
            final String key = String.valueOf(entry.getKey());
            final Map<String, Object> field = entry.getValue() instanceof Map
                    ? (Map<String, Object>) entry.getValue()
                    : Map.of();
            final Object value = prompter.prompt(key, field, required.contains(key));
            if (value != null) {
                content.put(key, value);
            }
        }
        return content;
    }

    private static Set<String> requiredKeys(final Map<String, Object> schema) {
        final Object req = schema.get("required");
        if (!(req instanceof List<?> list)) {
            return Set.of();
        }
        return list.stream().map(String::valueOf).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * @return the raw input line, or {@code null} on stdin EOF.
     */
    private String readLine(final String prompt) {
        System.out.print(prompt);
        System.out.flush();
        try {
            return reader.readLine();
        } catch (IOException e) {
            log.warn("Terminal read failed during elicitation: {}", e.getMessage());
            return null;
        }
    }
}
