package ai.korza.poc.common;

/**
 * Approval technique flagged for a given (agent, tool). FORM/URL/BACKCHANNEL
 * match the MCP elicitation surface (architecture.md §3); CIBA is P2.
 * Absence (null) means the tool runs without HITL.
 */
public enum ElicitationMethod {
    FORM,
    URL,
    BACKCHANNEL,
    CIBA
}
