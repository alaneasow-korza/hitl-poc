package ai.korza.poc.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Renders a single JSON-schema field as a terminal prompt and parses the
 * user's reply into the right Java type for the MCP elicitation content map.
 *
 * <p>Field-type dispatch covers everything MCP 2025-11-25 §3.3 allows for
 * form-mode requestedSchema: {@code string} (incl. {@code format}, {@code enum},
 * {@code oneOf}), {@code integer}/{@code number}, {@code boolean}, and {@code
 * array} of {@code items.enum} or {@code items.anyOf}.
 *
 * <p>Defaults are pre-filled (empty reply → default). Required fields without
 * a default re-prompt up to {@code MAX_REQUIRED_RETRIES} times before giving
 * up and returning an empty value (the server's schema validation will reject
 * it, the orchestrator will report it, and the chat session stays alive).
 */
@Component
public class SchemaFieldPrompter {

    private static final Logger log = LoggerFactory.getLogger(SchemaFieldPrompter.class);
    private static final int MAX_REQUIRED_RETRIES = 3;

    private final BufferedReader reader;

    public SchemaFieldPrompter(final BufferedReader terminalReader) {
        this.reader = terminalReader;
    }

    public Object prompt(final String key, final Map<String, Object> field, final boolean required) {
        final String type = stringValue(field, "type", "string");
        return switch (type) {
            case "boolean" -> readBoolean(key, field, required);
            case "integer" -> readInteger(key, field, required);
            case "number"  -> readNumber(key, field, required);
            case "array"   -> readArray(key, field, required);
            default        -> readString(key, field, required);
        };
    }

    // ── Strings ───────────────────────────────────────────────────────────

    private Object readString(final String key, final Map<String, Object> field, final boolean required) {
        final List<EnumOption> options = stringEnumOptions(field);
        if (!options.isEmpty()) {
            return readEnumChoice(key, field, options, required);
        }
        return readFreeString(key, field, required);
    }

    private Object readFreeString(final String key, final Map<String, Object> field, final boolean required) {
        final Object defVal = field.get("default");
        final String title = stringValue(field, "title", key);
        final String format = stringValue(field, "format", null);
        final String hint = format != null ? " (format: " + format + ")" : "";
        for (int attempt = 0; attempt <= MAX_REQUIRED_RETRIES; attempt++) {
            describeHeader(key, field);
            final String line = readLine(promptLabel(title, defVal) + hint + ": ");
            if (line == null) {
                return defaultOrEmpty(defVal);
            }
            final String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                if (defVal != null) {
                    return defVal;
                }
                if (!required) {
                    return "";
                }
                System.out.println("  (required — please answer)");
                continue;
            }
            return trimmed;
        }
        return defaultOrEmpty(defVal);
    }

    private Object readEnumChoice(final String key, final Map<String, Object> field,
                                  final List<EnumOption> options, final boolean required) {
        final Object defVal = field.get("default");
        final String title = stringValue(field, "title", key);
        for (int attempt = 0; attempt <= MAX_REQUIRED_RETRIES; attempt++) {
            describeHeader(key, field);
            renderOptions(options, defVal);
            final String line = readLine(promptLabel(title, displayLabel(options, defVal)) + " [number]: ");
            if (line == null) {
                return defaultOrEmpty(defVal);
            }
            final String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                if (defVal != null) {
                    return defVal;
                }
                if (!required) {
                    return null;
                }
                System.out.println("  (required — please pick one)");
                continue;
            }
            try {
                final int idx = Integer.parseInt(trimmed) - 1;
                if (idx < 0 || idx >= options.size()) {
                    System.out.println("  (out of range, try 1–" + options.size() + ")");
                    continue;
                }
                return options.get(idx).constant();
            } catch (NumberFormatException ex) {
                System.out.println("  (not a number — pick by index)");
            }
        }
        return defaultOrEmpty(defVal);
    }

    // ── Numbers ───────────────────────────────────────────────────────────

    private Object readInteger(final String key, final Map<String, Object> field, final boolean required) {
        final Object defVal = field.get("default");
        final String title = stringValue(field, "title", key);
        final String range = numericRangeHint(field);
        for (int attempt = 0; attempt <= MAX_REQUIRED_RETRIES; attempt++) {
            describeHeader(key, field);
            final String line = readLine(promptLabel(title, defVal) + range + ": ");
            if (line == null) {
                return defaultOrEmpty(defVal);
            }
            final String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                if (defVal != null) {
                    return defVal;
                }
                if (!required) {
                    return null;
                }
                System.out.println("  (required — please answer)");
                continue;
            }
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                System.out.println("  (not an integer)");
            }
        }
        return defaultOrEmpty(defVal);
    }

    private Object readNumber(final String key, final Map<String, Object> field, final boolean required) {
        final Object defVal = field.get("default");
        final String title = stringValue(field, "title", key);
        final String range = numericRangeHint(field);
        for (int attempt = 0; attempt <= MAX_REQUIRED_RETRIES; attempt++) {
            describeHeader(key, field);
            final String line = readLine(promptLabel(title, defVal) + range + ": ");
            if (line == null) {
                return defaultOrEmpty(defVal);
            }
            final String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                if (defVal != null) {
                    return defVal;
                }
                if (!required) {
                    return null;
                }
                System.out.println("  (required — please answer)");
                continue;
            }
            try {
                return Double.parseDouble(trimmed);
            } catch (NumberFormatException ex) {
                System.out.println("  (not a number)");
            }
        }
        return defaultOrEmpty(defVal);
    }

    // ── Boolean ───────────────────────────────────────────────────────────

    private Object readBoolean(final String key, final Map<String, Object> field, final boolean required) {
        final Object defVal = field.get("default");
        final String title = stringValue(field, "title", key);
        final String defLabel = defVal instanceof Boolean b ? (b ? "Y/n" : "y/N") : "y/n";
        for (int attempt = 0; attempt <= MAX_REQUIRED_RETRIES; attempt++) {
            describeHeader(key, field);
            final String line = readLine(title + " [" + defLabel + "]: ");
            if (line == null) {
                return defaultOrEmpty(defVal);
            }
            final String trimmed = line.strip().toLowerCase();
            if (trimmed.isEmpty()) {
                if (defVal instanceof Boolean) {
                    return defVal;
                }
                if (!required) {
                    return null;
                }
                System.out.println("  (required — y or n)");
                continue;
            }
            if (trimmed.equals("y") || trimmed.equals("yes") || trimmed.equals("true") || trimmed.equals("1")) {
                return Boolean.TRUE;
            }
            if (trimmed.equals("n") || trimmed.equals("no") || trimmed.equals("false") || trimmed.equals("0")) {
                return Boolean.FALSE;
            }
            System.out.println("  (please answer y or n)");
        }
        return defaultOrEmpty(defVal);
    }

    // ── Array (multi-select) ──────────────────────────────────────────────

    private Object readArray(final String key, final Map<String, Object> field, final boolean required) {
        final Map<String, Object> items = mapValue(field, "items");
        if (items == null) {
            log.warn("Array field '{}' has no items schema; treating as raw string list", key);
            return List.of();
        }
        final List<EnumOption> options = itemsEnumOptions(items);
        if (options.isEmpty()) {
            log.warn("Array field '{}' items has no enum/anyOf; not supported in this prompter", key);
            return List.of();
        }
        final Integer minItems = intValue(field, "minItems");
        final Integer maxItems = intValue(field, "maxItems");
        final String title = stringValue(field, "title", key);
        for (int attempt = 0; attempt <= MAX_REQUIRED_RETRIES; attempt++) {
            describeHeader(key, field);
            renderOptions(options, null);
            final String range = (minItems == null && maxItems == null)
                    ? ""
                    : " (" + (minItems == null ? 0 : minItems) + "–" + (maxItems == null ? options.size() : maxItems) + ")";
            final String line = readLine(title + " — comma-separated numbers" + range + ": ");
            if (line == null) {
                return List.of();
            }
            final String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                if (required && minItems != null && minItems > 0) {
                    System.out.println("  (required — at least " + minItems + ")");
                    continue;
                }
                return List.of();
            }
            try {
                final List<Object> values = new ArrayList<>();
                for (final String token : trimmed.split(",")) {
                    final int idx = Integer.parseInt(token.strip()) - 1;
                    if (idx < 0 || idx >= options.size()) {
                        throw new NumberFormatException("Index out of range: " + (idx + 1));
                    }
                    values.add(options.get(idx).constant());
                }
                if (minItems != null && values.size() < minItems) {
                    System.out.println("  (need at least " + minItems + ")");
                    continue;
                }
                if (maxItems != null && values.size() > maxItems) {
                    System.out.println("  (at most " + maxItems + ")");
                    continue;
                }
                return values;
            } catch (NumberFormatException ex) {
                System.out.println("  (please use indices, e.g. 1,3)");
            }
        }
        return List.of();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private static List<EnumOption> stringEnumOptions(final Map<String, Object> field) {
        final List<Object> oneOf = listValue(field, "oneOf");
        if (oneOf != null && !oneOf.isEmpty()) {
            return optionsFromOneOf(oneOf);
        }
        final List<Object> enumVals = listValue(field, "enum");
        if (enumVals != null && !enumVals.isEmpty()) {
            return enumVals.stream().map(v -> new EnumOption(v, String.valueOf(v))).toList();
        }
        return List.of();
    }

    private static List<EnumOption> itemsEnumOptions(final Map<String, Object> items) {
        final List<Object> anyOf = listValue(items, "anyOf");
        if (anyOf != null && !anyOf.isEmpty()) {
            return optionsFromOneOf(anyOf);
        }
        final List<Object> enumVals = listValue(items, "enum");
        if (enumVals != null && !enumVals.isEmpty()) {
            return enumVals.stream().map(v -> new EnumOption(v, String.valueOf(v))).toList();
        }
        return List.of();
    }

    private static List<EnumOption> optionsFromOneOf(final List<Object> alternatives) {
        final List<EnumOption> out = new ArrayList<>();
        for (final Object alt : alternatives) {
            if (alt instanceof Map<?, ?> m) {
                final Object constant = m.get("const");
                final Object title = m.get("title");
                if (constant != null) {
                    out.add(new EnumOption(constant, title != null ? String.valueOf(title) : String.valueOf(constant)));
                }
            }
        }
        return out;
    }

    private static void renderOptions(final List<EnumOption> options, final Object defaultValue) {
        for (int i = 0; i < options.size(); i++) {
            final EnumOption opt = options.get(i);
            final String marker = opt.constant().equals(defaultValue) ? " [default]" : "";
            System.out.printf("    %d) %s%s%n", i + 1, opt.title(), marker);
        }
    }

    private void describeHeader(final String key, final Map<String, Object> field) {
        final String desc = stringValue(field, "description", null);
        if (desc != null) {
            System.out.println("  " + key + " — " + desc);
        }
    }

    private static String promptLabel(final String title, final Object defaultValue) {
        if (defaultValue == null) {
            return "  " + title;
        }
        return "  " + title + " [default: " + defaultValue + "]";
    }

    private static String displayLabel(final List<EnumOption> options, final Object defaultValue) {
        if (defaultValue == null) {
            return null;
        }
        return options.stream()
                .filter(o -> o.constant().equals(defaultValue))
                .map(EnumOption::title)
                .findFirst()
                .orElse(String.valueOf(defaultValue));
    }

    private static String numericRangeHint(final Map<String, Object> field) {
        final Object min = field.get("minimum");
        final Object max = field.get("maximum");
        if (min == null && max == null) {
            return "";
        }
        return " (" + (min == null ? "—" : min) + ".." + (max == null ? "—" : max) + ")";
    }

    private static Object defaultOrEmpty(final Object defaultValue) {
        return defaultValue != null ? defaultValue : "";
    }

    private String readLine(final String prompt) {
        System.out.print(prompt);
        System.out.flush();
        try {
            return reader.readLine();
        } catch (IOException e) {
            log.warn("Terminal read failed during field prompt: {}", e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapValue(final Map<String, Object> source, final String key) {
        final Object v = source.get(key);
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listValue(final Map<String, Object> source, final String key) {
        final Object v = source.get(key);
        return v instanceof List ? (List<Object>) v : null;
    }

    private static String stringValue(final Map<String, Object> source, final String key, final String fallback) {
        final Object v = source.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    private static Integer intValue(final Map<String, Object> source, final String key) {
        final Object v = source.get(key);
        return v instanceof Number n ? n.intValue() : null;
    }

    /** Pair of (wire constant, display title) for enums and labelled multi-selects. */
    private record EnumOption(Object constant, String title) {
    }
}
