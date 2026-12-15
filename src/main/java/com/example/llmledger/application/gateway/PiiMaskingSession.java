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
        this(input, false);
    }

    PiiMaskingSession(ChatInput input, boolean preflight) {
        Set<String> reserved = new HashSet<>();
        input.messages().forEach(turn -> PiiDetector.PLACEHOLDER.matcher(turn.content())
            .results().map(MatchResult::group).forEach(reserved::add));
        Map<String, Integer> sequence = new HashMap<>();
        Map<Identifier, String> assigned = new HashMap<>();
        java.util.function.BiFunction<String, String, String> mask = (prefix, value) ->
            assigned.computeIfAbsent(new Identifier(prefix, value), ignored -> {
                String token;
                do {
                    token = "<" + prefix + "_" + sequence.merge(prefix, 1, Integer::sum) + ">";
                } while (reserved.contains(token));
                if (prefix.equals("UNKNOWN")) token = "[REDACTED_UNKNOWN]";
                originals.put(token, switch (prefix) {
                    case "API_KEY", "PASSWORD", "HOST", "LINK", "ORDER_ID", "TABLE", "COLUMN", "DATABASE", "PATH", "UNKNOWN" -> token;
                    default -> value;
                });
                return token;
            });
        var maskedTurns = input.messages().stream().map(turn -> {
            String content = PiiDetector.SENSITIVE.matcher(turn.content()).replaceAll(hit -> {
                String type = java.util.Arrays.stream(PiiDetector.TYPES).filter(name -> hit.group(name) != null)
                    .findFirst().orElseThrow();
                String value = hit.group(type);
                String prefix = switch (type) {
                    case "HONORIFIC", "NAMED" -> "NAME";
                    case "RANDOMID" -> "UNKNOWN";
                    case "PRIVATEIP" -> "HOST";
                    case "DBURL", "SECRET" -> "PASSWORD";
                    case "APIKEY" -> "API_KEY";
                    case "LABELEDEMAIL" -> "EMAIL";
                    case "LABELEDPHONE" -> "PHONE";
                    case "LABELEDRRN" -> "RRN";
                    case "CARNUMBER" -> "CAR_NUMBER";
                    case "INLINEORG" -> "ORG";
                    case "QUASIRESIDENCE", "INITIAL" -> "QUASI";
                    default -> type;
                };
                String replacement = mask.apply(prefix, value);
                String label = hit.group().substring(0, hit.start(type) - hit.start());
                return Matcher.quoteReplacement(label + replacement);
            });
            return new ChatInput.Turn(turn.role(), preflight ? ReviewIdentifiers.mask(content, mask) : content);
        }).toList();
        Map<String, String> knownEntities = new HashMap<>();
        assigned.forEach((identifier, token) -> {
            if (identifier.type().equals("NAME") || identifier.type().equals("ORG")
                    || preflight && switch (identifier.type()) {
                        case "PATH", "TABLE", "COLUMN", "DATABASE", "UNKNOWN" -> true;
                        case "ORDER_ID" -> identifier.value().matches(".*[a-zA-Z_-].*");
                        default -> false;
                    }) {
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
        var repeated = Pattern.compile("(?<![\\p{L}\\p{N}_<])(?:" + alternatives + ")"
            + "(?=(?:에게|으로|에서|은|는|이|가|을|를|의|과|와|도|님|로|이고|입니다)?(?![\\p{L}\\p{N}_>]))");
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

    String maskingSummary() {
        var counts = new LinkedHashMap<String, Integer>();
        for (String token : originals.keySet()) {
            String type = token.startsWith("[") ? "UNKNOWN" : token.substring(1, token.lastIndexOf('_'));
            String label = switch (type) {
                case "NAME" -> "이름";
                case "PHONE" -> "전화번호";
                case "EMAIL" -> "이메일";
                case "RRN" -> "주민등록번호";
                case "ACCOUNT" -> "계좌번호";
                case "CAR_NUMBER" -> "차량번호";
                case "ORG" -> "기관명";
                case "HOST" -> "호스트";
                case "ORDER_ID" -> "주문·식별 번호";
                case "COLUMN" -> "컬럼";
                case "TABLE" -> "테이블";
                case "DATABASE" -> "데이터베이스명";
                case "PATH" -> "서버 경로";
                case "PASSWORD", "API_KEY" -> "인증·접속 정보";
                case "UNKNOWN" -> "미확인 식별자";
                default -> "개인정보";
            };
            counts.merge(label, 1, Integer::sum);
        }
        return counts.entrySet().stream().map(e -> e.getKey() + " " + e.getValue() + "건")
            .collect(java.util.stream.Collectors.joining(", ")) + " 마스킹";
    }

    boolean hasType(String type) {
        return originals.keySet().stream().anyMatch(token -> token.startsWith("<" + type + "_"));
    }

    List<String> placeholders() {
        return List.copyOf(originals.keySet());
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
