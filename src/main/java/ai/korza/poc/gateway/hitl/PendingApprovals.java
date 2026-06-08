package ai.korza.poc.gateway.hitl;

import ai.korza.poc.common.ApprovalContext;
import ai.korza.poc.common.ApprovalOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of URL-mode elicitations awaiting an out-of-band
 * browser action.
 *
 * <p>Each entry pairs an {@link ApprovalContext} (used to render the
 * {@code /approve/{id}} HTML page) with a {@link CompletableFuture} that the
 * {@code ApprovalController} completes when the user clicks Approve / Decline
 * in the browser. The {@link UrlApprovalProvider} awaits the future with a
 * bounded timeout from {@link ElicitationProperties#effectiveTimeout()}.
 *
 * <p>Stage 3 scope. Stage 5 will replace this with a Postgres-backed,
 * sweeper-cleaned state machine (architecture.md §7–§8).
 */
@Component
public class PendingApprovals {

    private static final Logger log = LoggerFactory.getLogger(PendingApprovals.class);

    private final ConcurrentHashMap<UUID, Pending> pending = new ConcurrentHashMap<>();

    /**
     * Reserve a slot for an in-flight URL elicitation. The returned future
     * completes when the browser POSTs to {@code /approve/{id}}, when the
     * provider {@link #expire(UUID)}s on timeout, or never (caller must
     * bound its own wait).
     */
    public CompletableFuture<ApprovalOutcome> register(final UUID elicitationId, final ApprovalContext context) {
        final CompletableFuture<ApprovalOutcome> future = new CompletableFuture<>();
        pending.put(elicitationId, new Pending(context, future));
        log.info("Pending URL approval registered: {} for ({}, {})",
                elicitationId, context.agentId(), context.toolName());
        return future;
    }

    /**
     * @return the {@link ApprovalContext} associated with this id, if still
     *         pending. Used by the HTML controller to render the page.
     */
    public Optional<ApprovalContext> peek(final UUID elicitationId) {
        final Pending p = pending.get(elicitationId);
        return p == null ? Optional.empty() : Optional.of(p.context);
    }

    /**
     * Resolve a pending approval. Returns {@code true} if a pending entry was
     * found and completed; {@code false} if the id is unknown (or already
     * resolved / expired). Always removes the entry on success.
     */
    public boolean resolve(final UUID elicitationId, final ApprovalOutcome outcome) {
        final Pending p = pending.remove(elicitationId);
        if (p == null) {
            log.warn("Resolve called on unknown elicitation id: {}", elicitationId);
            return false;
        }
        final boolean completed = p.future.complete(outcome);
        log.info("Pending URL approval resolved: {} -> {} (completed-now={})",
                elicitationId, outcome.decision(), completed);
        return completed;
    }

    /**
     * Expire a pending approval — same effect as {@link #resolve} but for
     * the provider's timeout path. Idempotent.
     */
    public void expire(final UUID elicitationId) {
        final Pending p = pending.remove(elicitationId);
        if (p != null) {
            log.warn("Pending URL approval expired: {}", elicitationId);
            p.future.complete(new ApprovalOutcome(
                    ai.korza.poc.common.ApprovalDecision.EXPIRED,
                    Map.of("reason", "browser_no_action")));
        }
    }

    private record Pending(ApprovalContext context, CompletableFuture<ApprovalOutcome> future) {
    }
}
