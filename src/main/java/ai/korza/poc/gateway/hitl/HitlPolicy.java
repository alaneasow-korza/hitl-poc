package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ElicitationMethod;

import java.util.Map;
import java.util.Optional;

/**
 * Port (DIP/ISP) over the (agent, tool) → elicitation policy. The
 * JSON-file impl ships now; a DB-backed impl can substitute later
 * without touching callers (LSP). See architecture.md §2.5.
 */
public interface HitlPolicy {

    /**
     * @return the required elicitation method for this (agent, tool) pair,
     *         or empty when the tool can run without HITL.
     */
    Optional<ElicitationMethod> methodFor(String agentId, String toolName);

    /**
     * @return the agent id that owns this tool, or empty if the tool is
     *         unknown to the manifest.
     */
    Optional<String> agentOf(String toolName);

    /**
     * @return the FORM-mode JSON-Schema for this (agent, tool) pair, or empty
     *         if none is declared. Meaningful only when the tool's elicitation
     *         method is {@link ElicitationMethod#FORM}; callers that get
     *         {@code empty()} should fall back to a sensible default schema.
     */
    Optional<Map<String, Object>> formSchemaFor(String agentId, String toolName);
}
