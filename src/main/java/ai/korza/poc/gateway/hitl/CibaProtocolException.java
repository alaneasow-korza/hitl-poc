package ai.korza.poc.gateway.hitl;

/**
 * Thrown when the IdP returns a malformed or non-protocol response during the
 * CIBA flow. Treated as {@link ai.korza.poc.common.ApprovalDecision#EXPIRED}
 * by {@link CibaApprovalProvider} so the gateway never silently grants.
 */
public class CibaProtocolException extends RuntimeException {
    public CibaProtocolException(final String message) {
        super(message);
    }

    public CibaProtocolException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
