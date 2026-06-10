package ai.korza.poc.calculator.tools;

import ai.korza.poc.common.AuditExportResult;
import ai.korza.poc.common.CalculationResult;
import ai.korza.poc.common.HistoryClearedResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Calculator agent tools. After the Stage 6-style split, this class is the
 * backend MCP server's <em>pure</em> tool surface — no HITL imports, no
 * policy lookup, no elicitation. The gateway in front of this server
 * (ai.korza.poc.gateway) is the policy enforcement point; the backend just
 * runs the operation when asked.
 *
 * <p>Each {@code @Tool} method emits {@code >> TOOL CALL} / {@code << TOOL
 * DONE} INFO logs so we can confirm the calculator process actually entered
 * the method.
 */
@Service
public class CalculatorTools {

    private static final Logger log = LoggerFactory.getLogger(CalculatorTools.class);

    private final Clock clock;

    public CalculatorTools(final Clock clock) {
        this.clock = clock;
    }

    @Tool(name = "calculator_add",
          description = "Add two integers and return the sum.")
    public CalculationResult add(
            @ToolParam(description = "First addend") final long a,
            @ToolParam(description = "Second addend") final long b) {
        return execute("add", a, b, () -> Math.addExact(a, b));
    }

    @Tool(name = "calculator_subtract",
          description = "Subtract the second integer from the first and return the difference.")
    public CalculationResult subtract(
            @ToolParam(description = "Minuend (the number subtracted from)") final long a,
            @ToolParam(description = "Subtrahend (the number to subtract)") final long b) {
        return execute("subtract", a, b, () -> Math.subtractExact(a, b));
    }

    @Tool(name = "calculator_multiply",
          description = "Multiply two integers and return the product.")
    public CalculationResult multiply(
            @ToolParam(description = "First factor") final long a,
            @ToolParam(description = "Second factor") final long b) {
        return execute("multiply", a, b, () -> Math.multiplyExact(a, b));
    }

    @Tool(name = "calculator_divide",
          description = "Integer-divide the first integer by the second and return the quotient.")
    public CalculationResult divide(
            @ToolParam(description = "Dividend") final long a,
            @ToolParam(description = "Divisor (must be non-zero)") final long b) {
        return execute("divide", a, b, () -> {
            if (b == 0L) {
                throw new IllegalArgumentException("Divisor must be non-zero");
            }
            return a / b;
        });
    }

    @Tool(name = "calculator_delete_history",
          description = "Permanently delete the calculator's saved operation history. "
                      + "Use this whenever the user asks to clear, reset, wipe, erase, purge, "
                      + "remove, or forget past calculations / their calculator log / their "
                      + "history. Returns a confirmation with the time it was cleared. "
                      + "Has no arguments — call with an empty object {}.")
    public HistoryClearedResult deleteHistory() {
        log.info(">> TOOL CALL  calculator_delete_history()");
        final HistoryClearedResult result = new HistoryClearedResult("ok", clock.instant());
        log.info("<< TOOL DONE  calculator_delete_history -> status={}", result.status());
        return result;
    }

    @Tool(name = "calculator_export_audit_log",
          description = "Export the calculator's complete audit log (every calculation "
                      + "and admin action ever recorded) as a downloadable report. "
                      + "Use this when the user asks to export, download, dump, share, "
                      + "or send out the audit trail / calculation history / activity log. "
                      + "Returns an export id and timestamp. Has no arguments — call with "
                      + "an empty object {}.")
    public AuditExportResult exportAuditLog() {
        log.info(">> TOOL CALL  calculator_export_audit_log()");
        final AuditExportResult result = new AuditExportResult(
                "ok",
                "exp-" + UUID.randomUUID(),
                clock.instant());
        log.info("<< TOOL DONE  calculator_export_audit_log -> exportId={}", result.exportId());
        return result;
    }

    private CalculationResult execute(final String operation,
                                      final long a,
                                      final long b,
                                      final LongSupplier compute) {
        log.info(">> TOOL CALL  calculator_{}(a={}, b={})", operation, a, b);
        try {
            final long result = compute.getAsLong();
            log.info("<< TOOL DONE  calculator_{} -> {}", operation, result);
            return new CalculationResult(operation, a, b, result);
        } catch (RuntimeException e) {
            log.warn("!! TOOL ERROR calculator_{}(a={}, b={}) -> {}: {}",
                    operation, a, b, e.getClass().getSimpleName(), e.getMessage());
            throw e;
        }
    }
}
