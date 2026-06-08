package ai.korza.poc.common;

/**
 * Outcome of an approval request. See architecture.md §2.5 and §7.
 */
public enum ApprovalDecision {
    GRANTED,
    DECLINED,
    CANCELLED,
    EXPIRED
}
