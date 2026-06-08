package ai.korza.poc.common;

import java.time.Instant;

/**
 * Result of {@code calculator_delete_history} — a destructive demo operation
 * the calculator agent gates via URL-mode HITL elicitation.
 */
public record HistoryClearedResult(
        String status,
        Instant clearedAt
) {
}
