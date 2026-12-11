package com.example.llmledger.application.gateway;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

final class PiiMaskingSession implements AutoCloseable {
    private record Identifier(String type, String value) {}

    private final Map<String, String> originals = new LinkedHashMap<>();
    private final StringBuilder pending = new StringBuilder();
    private final ChatInput maskedInput;
    private boolean closed;

    PiiMaskingSession(ChatInput input) {
        Set<String> reserved = new HashSet<>();
        input.messages().forEach(turn -> PiiDetector.PLACEHOLDER.matcher(turn.content())
            .results().map(MatchResult::group).forEach(reserved::add));
        Map<String, Integer> sequence = new HashMap<>();
        Map<Identifier, String> assigned = new HashMap<>();
        var maskedTurns = input.messages().stream().map(turn -> new ChatInput.Turn(turn.role(),
            PiiDetector.SENSITIVE.matcher(turn.content()).replaceAll(hit -> {
                String type = java.util.Arrays.stream(PiiDetector.TYPES).filter(name -> hit.group(name) != null)
                    .findFirst().orElseThrow();
                String value = hit.group(type);
                String prefix = switch (type) {
                    case "APIKEY" -> "API_KEY";
                    case "QUASIRESIDENCE", "INITIAL" -> "QUASI";
                    default -> type;
                };
                String replacement = assigned.computeIfAbsent(new Identifier(prefix, value), ignored -> {
                    String token;
                    do {
                        token = "<" + prefix + "_" + sequence.merge(prefix, 1, Integer::sum) + ">";
                    } while (reserved.contains(token));
                    originals.put(token, value);
                    return token;
                });
                String label = hit.group().substring(0, hit.start(type) - hit.start());
                return Matcher.quoteReplacement(label + replacement);
            }))).toList();
        Map<String, String> knownEntities = new HashMap<>();
        assigned.forEach((identifier, token) -> {
            if (identifier.type().equals("NAME") || identifier.type().equals("ORG")) {
                knownEntities.merge(identifier.value(), token, (first, second) ->
                    first.startsWith("<NAME_") ? first : second);
            }
        });
        if (knownEntities.isEmpty()) {
            maskedInput = new ChatInput(maskedTurns);
            return;
        }
        String alternatives = knownEntities.keySet().stream()
            .sorted(java.util.Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        var repeated = Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + alternatives + ")"
            + "(?=(?:에게|으로|에서|은|는|이|가|을|를|의|과|와|도|님)?(?![\\p{L}\\p{N}_]))");
        maskedInput = new ChatInput(maskedTurns.stream().map(turn -> new ChatInput.Turn(turn.role(),
            repeated.matcher(turn.content()).replaceAll(hit ->
                Matcher.quoteReplacement(knownEntities.get(hit.group()))))).toList());
    }

    ChatInput maskedInput() {
        return maskedInput;
    }

    boolean hasSensitiveData() {
        return !originals.isEmpty();
    }

    boolean hasType(String type) {
        return originals.keySet().stream().anyMatch(token -> token.startsWith("<" + type + "_"));
    }

    List<String> placeholders() {
        return List.copyOf(originals.keySet());
    }

    String restoreText(String text) {
        return PiiDetector.PLACEHOLDER.matcher(text).replaceAll(match ->
            Matcher.quoteReplacement(restoreForRescan(match.group())));
    }

    private String restoreForRescan(String token) {
        return token.startsWith("<ADDRESS_") || token.startsWith("<ID_") || token.startsWith("<LINK_")
            ? token : originals.getOrDefault(token, token);
    }

    Flux<String> restore(Flux<String> upstream) {
        if (!hasSensitiveData()) {
            return upstream;
        }
        return upstream.map(this::restoreChunk).filter(text -> !text.isEmpty())
            .concatWith(Mono.fromSupplier(this::trailingText).filter(text -> !text.isEmpty()));
    }

    private synchronized String trailingText() {
        return pending.toString();
    }

    private synchronized String restoreChunk(String chunk) {
        if (closed) {
            return "";
        }
        var output = new StringBuilder();
        for (int i = 0; i < chunk.length(); i++) {
            char character = chunk.charAt(i);
            if (character == '<' && !pending.isEmpty()) {
                output.append(pending);
                pending.setLength(0);
            }
            if (character == '<' || !pending.isEmpty()) {
                pending.append(character);
                if (character == '>') {
                    String token = pending.toString();
                    output.append(token.startsWith("<API_KEY_") || token.startsWith("<LINK_")
                        ? token : originals.getOrDefault(token, token));
                    pending.setLength(0);
                } else if (pending.length() >= PiiDetector.MAX_PLACEHOLDER_LENGTH
                        || character != '<' && !isTokenCharacter(character)) {
                    output.append(pending);
                    pending.setLength(0);
                }
            } else {
                output.append(character);
            }
        }
        return output.toString();
    }

    private static boolean isTokenCharacter(char value) {
        return value == '_' || value >= 'A' && value <= 'Z' || value >= '0' && value <= '9';
    }

    @Override
    public synchronized void close() {
        closed = true;
        originals.clear();
        pending.setLength(0);
    }
}
