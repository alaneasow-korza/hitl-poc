package ai.korza.poc.authchannel.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Module-local Clock + Jackson ObjectMapper beans. The auth-channel app
 * doesn't scan {@code ai.korza.poc.common}, so it can't reuse whatever Clock
 * the gateway side wires. Standalone by design — this app is meant to be
 * deployed independently.
 */
@Configuration
public class AuthChannelClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public ObjectMapper authChannelObjectMapper() {
        return new ObjectMapper();
    }
}
