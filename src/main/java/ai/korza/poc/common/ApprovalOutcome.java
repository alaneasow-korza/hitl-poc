package ai.korza.poc.common;

import java.util.Map;

/**
 * Technique-agnostic result of an approval request. {@code evidence} carries
 * whatever the technique produced — form fields (FORM), consent + elicitationId
 * (URL/BACKCHANNEL), or token + claims (CIBA). Always non-null, possibly empty.
 */
public record ApprovalOutcome(
        ApprovalDecision decision,
        Map<String, Object> evidence
) {
    public ApprovalOutcome {
        if (decision == null) {
            throw new IllegalArgumentException("decision must not be null");
        }
        evidence = (evidence == null) ? Map.of() : Map.copyOf(evidence);
    }
}
