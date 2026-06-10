package ai.korza.poc.authchannel.service;

import ai.korza.poc.authchannel.dto.KeycloakChannelRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of CIBA auth requests received from Keycloak that are
 * still awaiting a human decision. Each entry is keyed by a local UUID we
 * mint when Keycloak posts the request — using our own id (rather than the
 * Keycloak bearer token) keeps secrets out of approval URLs.
 *
 * <p>Stage 7 POC scope. Stage 5 will replace this with the same Postgres-backed
 * state machine used by {@link ai.korza.poc.gateway.hitl.PendingApprovals}.
 */
@Component
public class PendingDecisions {

    private static final Logger log = LoggerFactory.getLogger(PendingDecisions.class);

    private final ConcurrentHashMap<UUID, Pending> store = new ConcurrentHashMap<>();
    private final Clock clock;

    public PendingDecisions(final Clock clock) {
        this.clock = clock;
    }

    /**
     * Register an incoming Keycloak channel request and return the local id
     * that should appear in the approver's browser URL.
     */
    public UUID register(final KeycloakChannelRequest request, final String keycloakBearerToken) {
        final UUID id = UUID.randomUUID();
        store.put(id, new Pending(request, keycloakBearerToken, clock.instant()));
        log.info("Pending CIBA decision registered: id={} login_hint={} binding=\"{}\"",
                id, request.loginHint(), request.bindingMessage());
        return id;
    }

    public Optional<Pending> peek(final UUID id) {
        return Optional.ofNullable(store.get(id));
    }

    /** Remove and return the pending entry. Returns {@code Optional.empty()} if already consumed. */
    public Optional<Pending> consume(final UUID id) {
        final Pending p = store.remove(id);
        if (p == null) {
            log.warn("Consume called on unknown CIBA decision id: {}", id);
            return Optional.empty();
        }
        return Optional.of(p);
    }

    /**
     * Holds everything the channel needs to (a) render the approval page and
     * (b) post the decision back to Keycloak.
     */
    public record Pending(
            KeycloakChannelRequest request,
            String keycloakBearerToken,
            Instant receivedAt
    ) {
    }
}
