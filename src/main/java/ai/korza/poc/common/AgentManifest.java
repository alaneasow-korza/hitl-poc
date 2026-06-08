package ai.korza.poc.common;

import java.util.List;
import java.util.Map;

/**
 * Wire-format root for the agents-and-tools.json manifest.
 *
 * <p>Two purposes:
 * <ol>
 *   <li>HITL policy lookups by (agentId, toolName) — architecture.md §2.5.</li>
 *   <li>FORM-mode request schemas, composed from a shared
 *       {@link #formFieldCatalog()} of named field definitions.</li>
 * </ol>
 *
 * <p>For each FORM-flagged tool, the resolved schema is determined in this
 * order:
 * <ol>
 *   <li>If {@link ToolEntry#formSchema()} is present, use it verbatim
 *       (escape hatch for ad-hoc one-off forms).</li>
 *   <li>Else if {@link ToolEntry#formFields()} is present, compose a schema by
 *       picking those entries from {@link #formFieldCatalog()} and applying
 *       {@link ToolEntry#requiredFields()}.</li>
 *   <li>Else, the provider uses a built-in default (single
 *       {@code confirm: boolean}).</li>
 * </ol>
 *
 * @param formFieldCatalog Named field definitions shareable across tools
 *                         (e.g. "reason", "confirm"). May be {@code null} or
 *                         empty when no tool uses {@code formFields}.
 * @param agents           The agent → tool tree.
 */
public record AgentManifest(
        Map<String, Map<String, Object>> formFieldCatalog,
        List<AgentEntry> agents
) {

    public record AgentEntry(
            String id,
            String description,
            List<ToolEntry> tools
    ) {
    }

    /**
     * @param name              MCP tool name (e.g. {@code calculator_divide}).
     * @param elicitationMethod Approval technique, or {@code null} for no HITL.
     * @param formFields        Field ids to pick from the manifest's
     *                          {@code formFieldCatalog}. Order is preserved in
     *                          the rendered form.
     * @param requiredFields    Field ids the user must answer. Should be a
     *                          subset of {@code formFields}.
     * @param formSchema        Optional inline JSON-Schema fragment that
     *                          overrides {@code formFields}. Use for one-off
     *                          forms; prefer the catalog for reuse.
     */
    public record ToolEntry(
            String name,
            ElicitationMethod elicitationMethod,
            List<String> formFields,
            List<String> requiredFields,
            Map<String, Object> formSchema
    ) {
    }
}
