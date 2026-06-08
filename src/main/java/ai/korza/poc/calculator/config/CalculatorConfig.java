package ai.korza.poc.calculator.config;

import ai.korza.poc.calculator.tools.CalculatorTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class CalculatorConfig {

    @Bean
    public ToolCallbackProvider calculatorToolCallbacks(final CalculatorTools calculatorTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(calculatorTools)
                .build();
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
