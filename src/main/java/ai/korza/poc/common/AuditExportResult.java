package ai.korza.poc.common;

import java.time.Instant;

/**
 * Reply from {@code calculator_export_audit_log}. Carries a synthetic export
 * id and timestamp — the POC doesn't actually move bytes, but the shape is
 * what a real audit-export call would return so the LLM can quote it back.
 */
public record AuditExportResult(String status, String exportId, Instant exportedAt) {
}
