package com.example.llmledger.application.gateway;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

final class PiiMaskingSession implements AutoCloseable {
    private final Map<String, String> originals = new HashMap<>();
    private final StringBuilder pending = new StringBuilder();
    private final ChatInput maskedInput;
    private boolean closed;

    PiiMaskingSession(ChatInput input) {
        Set<String> reserved = new HashSet<>();
        input.messages().forEach(turn -> PiiDetector.PLACEHOLDER.matcher(turn.content())
            .results().map(MatchResult::group).forEach(reserved::add));
        Map<String, Integer> sequence = new HashMap<>();
        Map<String, String> assigned = new HashMap<>();
        maskedInput = new ChatInput(input.messages().stream().map(turn -> new ChatInput.Turn(turn.role(),
            PiiDetector.SENSITIVE.matcher(turn.content()).replaceAll(hit -> {
                String type = java.util.Arrays.stream(PiiDetector.TYPES).filter(name -> hit.group(name) != null)
                    .findFirst().orElseThrow();
                String value = hit.group();
                return assigned.computeIfAbsent(value, ignored -> {
                    String prefix = type.equals("APIKEY") ? "API_KEY" : type;
                    String token;
                    do {
                        token = "<" + prefix + "_" + sequence.merge(prefix, 1, Integer::sum) + ">";
                    } while (reserved.contains(token));
                    originals.put(token, value);
                    return token;
                });
            }))).toList());
    }

    ChatInput maskedInput() {
        return maskedInput;
    }

    boolean hasSensitiveData() {
        return !originals.isEmpty();
    }

    String restoreText(String text) {
        return PiiDetector.PLACEHOLDER.matcher(text).replaceAll(match ->
            Matcher.quoteReplacement(originals.getOrDefault(match.group(), match.group())));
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
                    output.append(originals.getOrDefault(token, token));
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