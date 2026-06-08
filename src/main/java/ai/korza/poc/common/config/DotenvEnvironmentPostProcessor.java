package ai.korza.poc.common.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Loads a {@code .env} file from the working directory and exposes its
 * {@code KEY=VALUE} lines as a Spring property source.
 *
 * <p>Registered in {@code META-INF/spring.factories} under
 * {@code org.springframework.boot.EnvironmentPostProcessor}. Runs before bean
 * creation so {@code ${KEY}} placeholders in {@code application*.yaml} resolve
 * from {@code .env} when the real env var is unset.
 *
 * <p>Precedence: OS environment &gt; .env &gt; YAML defaults. Achieved by
 * inserting the property source <em>after</em>
 * {@link StandardEnvironment#SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME} so OS env
 * is consulted first.
 *
 * <p>Local dev only — the file is gitignored and production should rely on real
 * environment variables / external secret managers.
 *
 * <p>Note: SLF4J logging is not yet initialized during environment
 * post-processing, so summary output goes to stderr.
 */
public class DotenvEnvironmentPostProcessor implements EnvironmentPostProcessor {

    private static final String DEFAULT_FILE_NAME = ".env";
    private static final String PROPERTY_SOURCE_NAME = "dotenvFile";

    @Override
    public void postProcessEnvironment(final ConfigurableEnvironment environment,
                                       final SpringApplication application) {
        final Path dotenv = Paths.get(DEFAULT_FILE_NAME);
        if (!Files.isRegularFile(dotenv)) {
            return;
        }
        final Map<String, Object> values = parse(dotenv);
        if (values.isEmpty()) {
            return;
        }
        final MapPropertySource source = new MapPropertySource(PROPERTY_SOURCE_NAME, values);
        environment.getPropertySources()
                .addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source);
        System.err.printf("[dotenv] loaded %d entries from %s (OS env still wins)%n",
                values.size(), dotenv.toAbsolutePath());
    }

    private static Map<String, Object> parse(final Path file) {
        final Map<String, Object> map = new LinkedHashMap<>();
        try {
            final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int lineNo = 1; lineNo <= lines.size(); lineNo++) {
                parseLine(lines.get(lineNo - 1), file, lineNo).ifPresent(e -> map.put(e.key, e.value));
            }
        } catch (IOException e) {
            System.err.printf("[dotenv] could not read %s: %s%n", file, e.getMessage());
        }
        return map;
    }

    private static Optional<Entry> parseLine(final String rawLine, final Path file, final int lineNo) {
        String line = rawLine.strip();
        if (line.isEmpty() || line.startsWith("#")) {
            return Optional.empty();
        }
        if (line.startsWith("export ")) {
            line = line.substring("export ".length()).stripLeading();
        }
        final int eq = line.indexOf('=');
        if (eq <= 0) {
            System.err.printf("[dotenv] ignoring malformed line %s:%d (expected KEY=VALUE)%n", file, lineNo);
            return Optional.empty();
        }
        final String key = line.substring(0, eq).strip();
        final String value = unquote(line.substring(eq + 1).strip());
        return Optional.of(new Entry(key, value));
    }

    private static String unquote(final String value) {
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private record Entry(String key, String value) {
    }
}
