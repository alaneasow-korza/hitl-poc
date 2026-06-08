package ai.korza.poc.calculator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Backend MCP server: a pure tool host. Sits behind the gateway on a private
 * port (default 9001). No HITL, no policy, no elicitation — those concerns
 * live in the gateway in front of this process.
 */
@SpringBootApplication(scanBasePackages = {
        "ai.korza.poc.calculator",
        "ai.korza.poc.common"
})
public class CalculatorApplication {

    public static void main(final String[] args) {
        SpringApplication.run(CalculatorApplication.class, args);
    }
}
