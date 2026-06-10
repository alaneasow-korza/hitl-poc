package ai.korza.poc.authchannel.dto;

/**
 * Status values Keycloak's CIBA callback endpoint understands.
 * <ul>
 *   <li>{@code SUCCEED}    — the approver approved. Keycloak will start
 *       issuing tokens on the next poll.</li>
 *   <li>{@code CANCELLED}  — the approver actively declined. Keycloak will
 *       return {@code access_denied} on the next poll.</li>
 *   <li>{@code UNAUTHORIZED} — the channel rejected the request outright
 *       (e.g. user not authenticated). Reserved; not produced by the POC UI.</li>
 * </ul>
 */
public enum DecisionStatus {
    SUCCEED,
    CANCELLED,
    UNAUTHORIZED
}
