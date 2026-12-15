package com.example.llmledger.domain.preflight;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Immutable classpath policy. Read once, never on a request's reactive path. */
final class PreflightPolicy {
    private static final Map<String, String> MESSAGES = load("messages");
    private static final Map<String, String> REFERENCES = load("reference");
    private static final Map<String, Pattern> RULES = load("rules").entrySet().stream()
        .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> Pattern.compile(entry.getValue())));

    private PreflightPolicy() {}

    static String text(String key) {
        return Objects.requireNonNull(MESSAGES.get(key), () -> "Missing preflight message: " + key);
    }

    static Pattern rule(String key) {
        return Objects.requireNonNull(RULES.get(key), () -> "Missing preflight rule: " + key);
    }

    static String reference(String key) {
        return REFERENCES.get(key);
    }

    static String describeTechnology(String name, java.util.Set<String> present) {
        String key = "tech." + name.replace(" ", "");
        String required = MESSAGES.get(key + ".requires");
        if (required != null && !present.contains(required)) return name;
        return MESSAGES.getOrDefault(key, name);
    }

    private static Map<String, String> load(String name) {
        String path = "/preflight/" + name + ".properties";
        var entries = new Properties();
        try (var input = PreflightPolicy.class.getResourceAsStream(path)) {
            if (input == null && name.equals("reference")) return Map.of();
            entries.load(new InputStreamReader(Objects.requireNonNull(input, path), StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new UncheckedIOException(path, error);
        }
        return entries.stringPropertyNames().stream().collect(Collectors.toUnmodifiableMap(key -> key, entries::getProperty));
    }
}
