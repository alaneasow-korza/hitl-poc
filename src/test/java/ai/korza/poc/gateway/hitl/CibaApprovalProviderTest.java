package ai.korza.poc.gateway.hitl;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the binding-message sanitiser. The interesting behaviour lives in a
 * pure static so unit tests can pin the Keycloak compliance contract without
 * standing up Spring or Keycloak.
 *
 * <p>Keycloak 26.6.3 enforces (per disassembled {@code
 * BackchannelAuthenticationEndpoint}):
 * <ul>
 *   <li>Max 50 characters.</li>
 *   <li>Only {@code [a-zA-Z0-9_.-]}.</li>
 * </ul>
 */
class CibaApprovalProviderTest {

    @Test
    void replacesSpacesAndPunctuationWithUnderscores() {
        // Real message we used to produce before the Keycloak-validation bug surfaced.
        final String raw = "Approve calculator_export_audit_log with arguments {}";

        final String result = CibaApprovalProvider.sanitizeBindingMessage(raw);

        assertThat(result).matches("[a-zA-Z0-9_.-]+");
        assertThat(result).doesNotContain(" ", "{", "}", ",", "=");
    }

    @Test
    void truncatesTo50Characters() {
        final String raw = "a".repeat(80);

        final String result = CibaApprovalProvider.sanitizeBindingMessage(raw);

        assertThat(result).hasSize(50);
    }

    @Test
    void truncatesAfterSanitising() {
        // "x!" repeated → each '!' becomes '_', then the 60-char result is
        // truncated to 50. Uses non-whitespace punctuation so the blank-input
        // fallback (which returns "approval") doesn't fire first.
        final String raw = "x!".repeat(30);

        final String result = CibaApprovalProvider.sanitizeBindingMessage(raw);

        assertThat(result).hasSize(50).matches("(x_)+");
    }

    @Test
    void leavesCompliantStringUnchanged() {
        final String raw = "approve_calculator_export_audit_log";

        final String result = CibaApprovalProvider.sanitizeBindingMessage(raw);

        assertThat(result).isEqualTo(raw);
    }

    @Test
    void preservesAllowedSpecialCharacters() {
        final String raw = "tool.v1-final_check.42";

        final String result = CibaApprovalProvider.sanitizeBindingMessage(raw);

        assertThat(result).isEqualTo(raw);
    }

    @Test
    void fallsBackForNull() {
        assertThat(CibaApprovalProvider.sanitizeBindingMessage(null)).isEqualTo("approval");
    }

    @Test
    void fallsBackForBlank() {
        assertThat(CibaApprovalProvider.sanitizeBindingMessage("   ")).isEqualTo("approval");
    }

    @Test
    void enforcesKeycloakCompliancePerSpec() {
        // Property-style sweep: every output must satisfy the Keycloak rule.
        final String[] inputs = {
                "Approve foo with bar",
                "{a=10, b=5}",
                "tool/path/v2",
                "user@host: do thing!",
                "approve_x".repeat(20)
        };

        for (final String raw : inputs) {
            final String result = CibaApprovalProvider.sanitizeBindingMessage(raw);
            assertThat(result)
                    .as("input=%s", raw)
                    .hasSizeLessThanOrEqualTo(50)
                    .matches("[a-zA-Z0-9_.-]+");
        }
    }
}
