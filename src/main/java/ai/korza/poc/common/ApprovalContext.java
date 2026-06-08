package ai.korza.poc.common;

import java.util.Map;

/**
 * Technique-agnostic input to an {@code ApprovalProvider}.
 * The provider sees who's asking and for what — not how to gather the answer.
 */
public record ApprovalContext(
        String agentId,
        String toolName,
        Map<String, Object> arguments
) {
}
