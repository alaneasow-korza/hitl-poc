package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.AgentManifest;
import ai.korza.poc.common.AgentManifest.AgentEntry;
import ai.korza.poc.common.AgentManifest.ToolEntry;
import ai.korza.poc.common.ElicitationMethod;
import ai.korza.poc.gateway.exception.ResourceNotFoundException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Loads the (agent, tool) → policy from a JSON resource once at startup and
 * serves it from in-memory indexes. Pure lookup — no I/O on the hot path.
 *
 * <p>Schema resolution per FORM tool happens at load time and uses this order
 * (also documented on {@link AgentManifest}):
 * <ol>
 *   <li>Tool's inline {@code formSchema} → used verbatim.</li>
 *   <li>Tool's {@code formFields} → composed from the manifest's
 *       {@code formFieldCatalog} with {@code requiredFields}.</li>
 *   <li>No schema configured → the provider falls back to a built-in default.</li>
 * </ol>
 *
 * <p>Indexes:
 * <pre>
 *   methods[(agent, tool)]      → ElicitationMethod   (only when HITL applies)
 *   formSchemas[(agent, tool)]  → JSON-Schema map     (resolved at load time)
 *   agentByTool[tool]           → agentId
 * </pre>
 */
public class JsonFileHitlPolicy implements HitlPolicy {

    private static final Logger log = LoggerFactory.getLogger(JsonFileHitlPolicy.class);

    private final Map<PolicyKey, ElicitationMethod> methods;
    private final Map<PolicyKey, Map<String, Object>> formSchemas;
    private final Map<String, String> agentByTool;

    public JsonFileHitlPolicy(final Resource manifestResource, final ObjectMapper objectMapper) {
        final AgentManifest manifest = read(manifestResource, objectMapper);
        final Map<String, Map<String, Object>> catalog =
                manifest.formFieldCatalog() != null ? manifest.formFieldCatalog() : Map.of();

        final Map<PolicyKey, ElicitationMethod> m = new HashMap<>();
        final Map<PolicyKey, Map<String, Object>> s = new HashMap<>();
        final Map<String, String> a = new HashMap<>();

        for (final AgentEntry agent : manifest.agents()) {
            for (final ToolEntry tool : agent.tools()) {
                final PolicyKey key = new PolicyKey(agent.id(), tool.name());
                a.put(tool.name(), agent.id());
                if (tool.elicitationMethod() != null) {
                    m.put(key, tool.elicitationMethod());
                }
                final Map<String, Object> resolvedSchema = resolveSchema(tool, catalog);
                if (resolvedSchema != null) {
                    s.put(key, resolvedSchema);
                }
            }
        }
        this.methods = Map.copyOf(m);
        this.formSchemas = Map.copyOf(s);
        this.agentByTool = Map.copyOf(a);

        log.info("HITL policy loaded: {} tools across {} agents; {} require elicitation; "
                        + "{} have a resolved form schema; catalog fields: {}",
                agentByTool.size(), manifest.agents().size(), methods.size(),
                formSchemas.size(), catalog.keySet());
        agentByTool.forEach((tool, agentId) -> {
            final PolicyKey k = new PolicyKey(agentId, tool);
            final ElicitationMethod method = methods.get(k);
            final String schemaSource = method != ElicitationMethod.FORM ? "n/a"
                    : (formSchemas.containsKey(k) ? schemaFieldNames(formSchemas.get(k)) : "default-fallback");
            log.info("  policy: ({}, {}) -> method={} formSchema={}",
                    agentId, tool, method, schemaSource);
        });
    }

    @Override
    public Optional<ElicitationMethod> methodFor(final String agentId, final String toolName) {
        return Optional.ofNullable(methods.get(new PolicyKey(agentId, toolName)));
    }

    @Override
    public Optional<String> agentOf(final String toolName) {
        return Optional.ofNullable(agentByTool.get(toolName));
    }

    @Override
    public Optional<Map<String, Object>> formSchemaFor(final String agentId, final String toolName) {
        return Optional.ofNullable(formSchemas.get(new PolicyKey(agentId, toolName)));
    }

    /**
     * @return the resolved schema for this tool, or {@code null} if no
     *         schema was declared at all (the provider then uses its
     *         built-in default). An explicit {@code "formFields": []} is
     *         distinct from "no declaration": it composes to an empty schema
     *         (consent-only — the terminal renders just the Submit prompt).
     */
    private static Map<String, Object> resolveSchema(final ToolEntry tool,
                                                     final Map<String, Map<String, Object>> catalog) {
        if (tool.formSchema() != null && !tool.formSchema().isEmpty()) {
            return Map.copyOf(tool.formSchema());
        }
        if (tool.formFields() == null) {
            return null;
        }
        return composeFromCatalog(tool, catalog);
    }

    private static Map<String, Object> composeFromCatalog(final ToolEntry tool,
                                                          final Map<String, Map<String, Object>> catalog) {
        final Map<String, Object> properties = new LinkedHashMap<>();
        for (final String fieldId : tool.formFields()) {
            final Map<String, Object> def = catalog.get(fieldId);
            if (def == null) {
                throw new IllegalStateException(
                        "Tool '" + tool.name() + "' references formField '" + fieldId
                        + "' which is not defined in formFieldCatalog. "
                        + "Available ids: " + catalog.keySet());
            }
            properties.put(fieldId, Map.copyOf(def));
        }

        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (tool.requiredFields() != null && !tool.requiredFields().isEmpty()) {
            for (final String reqId : tool.requiredFields()) {
                if (!properties.containsKey(reqId)) {
                    log.warn("Tool '{}' marks '{}' as required but doesn't list it in formFields — "
                                    + "JSON Schema validation will reject the form.",
                            tool.name(), reqId);
                }
            }
            schema.put("required", List.copyOf(tool.requiredFields()));
        }
        return schema;
    }

    private static String schemaFieldNames(final Map<String, Object> schema) {
        final Object props = schema.get("properties");
        if (props instanceof Map<?, ?> map) {
            return map.keySet().toString();
        }
        return "?";
    }

    private static AgentManifest read(final Resource resource, final ObjectMapper mapper) {
        if (!resource.exists()) {
            throw new ResourceNotFoundException("HITL manifest not found: " + resource.getDescription());
        }
        try (InputStream in = resource.getInputStream()) {
            return mapper.readValue(in, AgentManifest.class);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read HITL manifest " + resource.getDescription(), e);
        }
    }

    private record PolicyKey(String agentId, String toolName) {
    }
}
