package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalDecision;
import ai.korza.poc.common.ApprovalOutcome;
import ai.korza.poc.common.ElicitationMethod;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.ElicitRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * FORM-mode approval: sends an MCP {@code elicitation/create} (form schema)
 * back to the client, waits up to {@link ElicitationProperties#effectiveTimeout()}
 * for a response, and maps the {@code ACCEPT}/{@code DECLINE}/{@code CANCEL}
 * action to an {@link ApprovalDecision}.
 *
 * <p>The form's JSON-Schema is looked up <strong>per-tool</strong> via
 * {@link HitlPolicy#formSchemaFor(String, String)}. If a tool is flagged
 * {@code FORM} in the manifest but ships no {@code formSchema}, the provider
 * falls back to {@link #defaultSchema()} — a minimal confirm-only schema —
 * and logs a {@code WARN} so the omission is visible.
 *
 * <p>If the client is slow / hung / disconnected, the waiter returns
 * {@link ApprovalDecision#EXPIRED} instead of blocking forever or letting an
 * exception escape — this keeps the chat session alive (the tool call fails,
 * but the MCP transport stays up and the next message works).
 *
 * <p>The blocking call runs on a virtual-thread executor (see
 * {@link HitlConfig#elicitationExecutor()}), so a stuck waiter never pins an
 * OS thread.
 */
@Component
public class FormApprovalProvider implements ApprovalProvider {

    private static final Logger log = LoggerFactory.getLogger(FormApprovalProvider.class);

    private final ElicitationProperties properties;
    private final ExecutorService executor;
    private final HitlPolicy policy;

    public FormApprovalProvider(final ElicitationProperties properties,
                                final ExecutorService elicitationExecutor,
                                final HitlPolicy policy) {
        this.properties = properties;
        this.executor = elicitationExecutor;
        this.policy = policy;
    }

    @Override
    public ElicitationMethod method() {
        return ElicitationMethod.FORM;
    }

    @Override
    public ApprovalOutcome request(final ApprovalContext context, final McpSyncServerExchange exchange) {
        if (exchange == null) {
            throw new IllegalStateException(
                    "FORM elicitation requires an MCP exchange; none was bound to the tool call");
        }
        final boolean bypass = Boolean.TRUE.equals(properties.bypassCapabilityCheck());
        if (!bypass && !clientSupportsElicitation(exchange)) {
            log.warn("!! ELICIT UNSUPPORTED {} — client did not declare elicitation capability "
                            + "(likely an MCP bridge like mcp-remote that doesn't forward the declaration). "
                            + "Refusing the call rather than blocking forever. "
                            + "Set rsa.hitl.elicitation.bypass-capability-check=true to probe whether "
                            + "the client supports elicitation despite not advertising it.",
                    context.toolName());
            return new ApprovalOutcome(ApprovalDecision.DECLINED,
                    Map.of("reason", "client_no_elicitation_capability",
                           "hint", "Use a client that declares elicitation, or test via our terminal REPL."));
        }

        final Duration waitFor = properties.effectiveTimeout();
        final Map<String, Object> schema = resolveSchema(context);
        final ElicitRequest req = ElicitRequest
                .builder(buildPrompt(context), schema)
                .build();

        if (bypass) {
            log.warn(">> ELICIT FORM {} BYPASS=on — sending elicitation/create regardless of "
                            + "advertised client capabilities (diagnostic mode)", context.toolName());
            return forceElicitViaSession(exchange, req, waitFor, context);
        }

        log.info(">> ELICIT FORM {} ({}) wait={} fields={}",
                context.toolName(), context.arguments(), waitFor, schemaFieldNames(schema));

        final CompletableFuture<ElicitResult> future =
                CompletableFuture.supplyAsync(() -> exchange.createElicitation(req), executor);

        try {
            final ElicitResult result = future.get(waitFor.toMillis(), TimeUnit.MILLISECONDS);
            final ApprovalDecision decision = mapAction(result.action());
            log.info("<< ELICIT FORM {} -> {} (content={})",
                    context.toolName(), decision, result.content());
            return new ApprovalOutcome(decision, result.content() != null ? result.content() : Map.of());
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("!! ELICIT TIMEOUT {} after {} — returning EXPIRED, session stays open",
                    context.toolName(), waitFor);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "timeout", "waitedFor", waitFor.toString()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            log.warn("!! ELICIT INTERRUPTED {} — returning EXPIRED", context.toolName());
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "interrupted"));
        } catch (ExecutionException e) {
            log.error("!! ELICIT FAILED {} — returning EXPIRED to keep session alive",
                    context.toolName(), e.getCause() != null ? e.getCause() : e);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "error",
                           "cause", String.valueOf(e.getCause() != null ? e.getCause().getMessage() : e.getMessage())));
        }
    }

    /**
     * Diagnostic bypass — sends {@code elicitation/create} to the MCP peer
     * <strong>without</strong> the SDK's client-capability check. Used when a
     * client (e.g. Claude Desktop builds) natively supports elicitation but
     * doesn't advertise the capability in its initialize handshake.
     *
     * <p>Reflective access to {@code McpSyncServerExchange.exchange.session}
     * — the seam called out in architecture.md §5 option (a). If the client
     * actually supports elicitation, the dialog will render; if not, the call
     * will likely time out or return an error which we map to EXPIRED.
     *
     * <p>Not spec-compliant by design. Toggled via
     * {@code rsa.hitl.elicitation.bypass-capability-check=true}.
     */
    @SuppressWarnings("unchecked")
    private ApprovalOutcome forceElicitViaSession(final McpSyncServerExchange exchange,
                                                  final ElicitRequest req,
                                                  final Duration waitFor,
                                                  final ApprovalContext context) {
        try {
            final Field exchangeField = McpSyncServerExchange.class.getDeclaredField("exchange");
            exchangeField.setAccessible(true);
            final Object asyncExchange = exchangeField.get(exchange);

            final Field sessionField = asyncExchange.getClass().getDeclaredField("session");
            sessionField.setAccessible(true);
            final Object session = sessionField.get(asyncExchange);

            final TypeRef<ElicitResult> typeRef = new TypeRef<>() { };
            final Method sendRequest = findSendRequestMethod(session.getClass());
            if (sendRequest == null) {
                log.error("!! BYPASS FAILED {} — could not locate sendRequest(String, Object, TypeRef) on {}",
                        context.toolName(), session.getClass().getName());
                return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                        Map.of("reason", "bypass_no_send_request_method"));
            }

            final Object monoObj = sendRequest.invoke(session, "elicitation/create", req, typeRef);
            final Mono<ElicitResult> mono = (Mono<ElicitResult>) monoObj;
            final ElicitResult result = mono.block(waitFor);
            if (result == null) {
                log.warn("!! BYPASS NULL RESULT {} after {} — peer returned no body", context.toolName(), waitFor);
                return new ApprovalOutcome(ApprovalDecision.EXPIRED, Map.of("reason", "bypass_null_result"));
            }
            final ApprovalDecision decision = mapAction(result.action());
            log.info("<< ELICIT FORM (bypass) {} -> {} (content={})",
                    context.toolName(), decision, result.content());
            return new ApprovalOutcome(decision, result.content() != null ? result.content() : Map.of());

        } catch (NoSuchFieldException e) {
            log.error("!! BYPASS REFLECTION FAILED {} — SDK shape changed: {}", context.toolName(), e.getMessage());
            return new ApprovalOutcome(ApprovalDecision.EXPIRED, Map.of("reason", "bypass_reflection_no_field"));
        } catch (Throwable t) {
            log.error("!! BYPASS THREW {} for {} — peer likely doesn't support elicitation",
                    t.getClass().getSimpleName(), context.toolName(), t);
            return new ApprovalOutcome(ApprovalDecision.EXPIRED,
                    Map.of("reason", "bypass_threw", "error", String.valueOf(t)));
        }
    }

    private static Method findSendRequestMethod(final Class<?> sessionClass) {
        Class<?> c = sessionClass;
        while (c != null) {
            for (final Method m : c.getDeclaredMethods()) {
                if (!"sendRequest".equals(m.getName())) {
                    continue;
                }
                final Class<?>[] params = m.getParameterTypes();
                if (params.length == 3
                        && params[0] == String.class
                        && params[2] == TypeRef.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private Map<String, Object> resolveSchema(final ApprovalContext context) {
        return policy.formSchemaFor(context.agentId(), context.toolName())
                .orElseGet(() -> {
                    log.warn("No formSchema in manifest for ({}, {}) — using default confirm-only schema. "
                                    + "Add a `formSchema` entry to agents-and-tools.json to customise.",
                            context.agentId(), context.toolName());
                    return defaultSchema();
                });
    }

    /**
     * Per MCP 2025-11-25 §3.2: the server MUST NOT issue elicitation requests
     * to a client that hasn't declared the capability. The SDK enforces this
     * by throwing; we check upfront for a friendlier error path.
     */
    private static boolean clientSupportsElicitation(final McpSyncServerExchange exchange) {
        final var capabilities = exchange.getClientCapabilities();
        return capabilities != null && capabilities.elicitation() != null;
    }

    private static String buildPrompt(final ApprovalContext context) {
        return "Approve %s with arguments %s?".formatted(context.toolName(), context.arguments());
    }

    /**
     * Minimal fallback schema — a single required boolean. Used when the
     * manifest lists a tool as FORM-mode but doesn't ship a {@code formSchema}.
     */
    private static Map<String, Object> defaultSchema() {
        final Map<String, Object> confirm = new LinkedHashMap<>();
        confirm.put("type", "boolean");
        confirm.put("title", "Confirm operation");
        confirm.put("default", false);

        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of("confirm", confirm));
        schema.put("required", List.of("confirm"));
        return schema;
    }

    @SuppressWarnings("unchecked")
    private static List<String> schemaFieldNames(final Map<String, Object> schema) {
        final Object props = schema.get("properties");
        if (props instanceof Map<?, ?> map) {
            return map.keySet().stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private static ApprovalDecision mapAction(final ElicitResult.Action action) {
        return switch (action) {
            case ACCEPT -> ApprovalDecision.GRANTED;
            case DECLINE -> ApprovalDecision.DECLINED;
            case CANCEL -> ApprovalDecision.CANCELLED;
        };
    }
}
