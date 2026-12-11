package com.example.llmledger.application.gateway;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DocumentPrivacy {
    private static final Pattern SAFE_CANDIDATE = Pattern.compile("[\\p{L}\\p{M} .·'&()_-]{2,100}");

    private DocumentPrivacy() {}

    public static String prepare(String text) {
        try (var session = new PiiMaskingSession(ChatInput.text(text))) {
            return session.maskedInput().messages().getFirst().content();
        }
    }

    public static String apply(String prepared, List<Candidate> candidates) {
        if (candidates == null || candidates.size() > 64) {
            throw new IllegalArgumentException("Invalid privacy candidates");
        }
        var categories = new LinkedHashMap<String, Kind>();
        for (var candidate : candidates) {
            if (candidate == null || candidate.kind() == null || candidate.text() == null) {
                throw new IllegalArgumentException("Invalid privacy candidate");
            }
            if (!candidate.text().equals(candidate.text().strip())
                    || !SAFE_CANDIDATE.matcher(candidate.text()).matches()) {
                continue;
            }
            var existing = categories.putIfAbsent(candidate.text(), candidate.kind());
            if (existing != null && existing != candidate.kind()) {
                throw new IllegalArgumentException("Conflicting privacy candidate");
            }
        }
        if (categories.isEmpty()) {
            return prepared;
        }
        var alternatives = categories.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        var matches = Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + alternatives + ")"
            + "(?=(?:에게|으로|에서|은|는|이|가|을|를|의|과|와|도|님)?(?![\\p{L}\\p{N}_]))");
        String prefix = "가상";
        while (prepared.contains(prefix)) {
            prefix += "·";
        }
        final String aliasPrefix = prefix;
        var aliases = new HashMap<String, String>();
        var counters = new java.util.EnumMap<Kind, Integer>(Kind.class);
        return matches.matcher(prepared).replaceAll(hit -> {
            String alias = aliases.computeIfAbsent(hit.group(), original -> {
                var kind = categories.get(original);
                return aliasPrefix + kind.label + counters.merge(kind, 1, Integer::sum);
            });
            return Matcher.quoteReplacement(alias);
        });
    }

    public enum Kind {
        PERSON("인물"), COMPANY("회사"), SCHOOL("학교"), PROJECT("프로젝트"),
        LOCATION("지역"), RARE_DETAIL("이력");

        private final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    public record Candidate(String text, Kind kind) {}
}
