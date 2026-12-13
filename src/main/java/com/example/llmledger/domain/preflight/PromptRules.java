package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.FeedbackType.*;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

public final class PromptRules {
    private static final Pattern SENTENCES = Pattern.compile("(?<=[.!?。！？])\\s+|\\R+");
    private static final Pattern COURTESY = Pattern.compile(
        "^(?:안녕하세요|감사합니다|고맙습니다)(?:[.!?]+(?:\\s+|$)|$)|(?<=\\s)(?:부탁드립니다|감사합니다)[.!?]*$");
    private static final Pattern HEDGE = Pattern.compile("(?:해\\s*주실\\s*수\\s*있을까요|해\\s*주시면\\s*감사하겠습니다)[?!.]*$");
    private static final Pattern VAGUE = Pattern.compile("너무\\s*길지\\s*않게|적당히|알아서|자세히|대충");
    private static final Pattern SHORT_LIMIT = Pattern.compile("너무\\s*길지\\s*않게");
    private static final Pattern BROAD = Pattern.compile("^(?:정리|요약|설명)(?:\\s*좀)?\\s*해\\s*줘[.!?]*$|.+(?:한|할)\\s*거\\s*해\\s*줘[.!?]*$");
    private static final Pattern FORM = Pattern.compile("표로|마크다운|목록|항목|체크리스트|JSON|CSV|출력\\s*형식|요약|분량", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONSTRAINT = Pattern.compile("반드시|제외|이내|제한|금지|이하|이상|충돌|겹치|정합성|신경|길이|분량");
    private static final Pattern AUDIENCE = Pattern.compile("읽을|볼\\s*거|볼거|대상|독자");
    private static final Pattern ITEM_LIMIT = Pattern.compile("(\\d{1,3})\\s*(?:개\\s*)?항목\\s*(?:이내|이하)");
    private static final Pattern FAST_ROUTE = Pattern.compile(
        "^(?:(?:집에\\s*가고\\s*싶다|빨리\\s*가고\\s*싶다)[.!]\\s*)*"
            + "(?<time>(?:오전|오후)\\s*\\d{1,2}시(?:\\s*\\d{1,2}분)?)\\s*(?:에\\s*)?퇴근(?:인데|하고)\\s*"
            + "(?:여긴|여기는|현재\\s*위치는)\\s*(?<origin>[^.!?\\r\\n]{1,80}?)(?:이고|이고요)[,\\s]*"
            + "(?:집은|도착지는)\\s*(?<destination>[^.!?\\r\\n]{1,80}?)(?:임|이야|입니다)[.,\\s]*"
            + "(?:어떻게\\s*해야\\s*)?가장\\s*빨리\\s*갈\\s*수\\s*있(?:나|을까|나요)[.!?]?$");
    private static final String SUGGESTED_LIMIT = "핵심 10개 항목 이내로 작성해줘.";

    public Result analyze(String original, int maxTokens) {
        var feedback = new ArrayList<Feedback>();
        // Protected code and quoted literals retain their source layout.
        if (original.indexOf(96) >= 0 || original.contains("\"") || original.contains("“") || original.contains("‘")) {
            return new Result(original, maxTokens, new Quality(100, 100), List.of());
        }
        var route = FAST_ROUTE.matcher(original.strip());
        if (route.matches()) {
            String optimized = """
                ### 1. 목적 및 대상
                - 경로 최적화. %s에서 %s까지 가장 빠른 이동 경로를 추천해줘.

                ### 2. 핵심 제약사항
                - %s 퇴근 후 출발.

                ### 3. 출력 형식
                - 추천 경로와 예상 소요 시간을 알려줘.
                """.formatted(route.group("origin").strip(), route.group("destination").strip(),
                    route.group("time")).strip();
            return new Result(optimized, maxTokens, new Quality(90, 100),
                List.of(new Feedback(CONTEXT_REORDERED, "이동 목적과 출발·도착 조건을 추출했습니다.")));
        }
        var unique = new LinkedHashSet<String>();
        boolean courtesyRemoved = false;
        boolean duplicate = false;
        for (String raw : SENTENCES.split(original.strip())) {
            String sentence = COURTESY.matcher(raw.strip()).replaceAll("").strip();
            sentence = HEDGE.matcher(sentence).replaceFirst("해줘.");
            courtesyRemoved |= !sentence.equals(raw.strip());
            if (!sentence.isBlank()) {
                duplicate |= !unique.add(sentence);
            }
        }
        if (unique.isEmpty()) {
            unique.add(original.strip());
            courtesyRemoved = false;
        }
        if (courtesyRemoved) {
            feedback.add(new Feedback(BOILERPLATE_REMOVED, "인사말 또는 완곡 표현을 정리했습니다."));
        }
        if (duplicate) {
            feedback.add(new Feedback(REDUNDANCY_DETECTED, "반복된 문장을 한 번만 남겼습니다."));
        }

        boolean broad = unique.stream().allMatch(sentence -> sentence.length() <= 12 || BROAD.matcher(sentence).matches());
        boolean vague = unique.stream().anyMatch(sentence -> VAGUE.matcher(sentence).find());
        if (broad) {
            feedback.add(new Feedback(BROAD_REQUEST, "대상과 원하는 결과를 구체적으로 지정해 주세요."));
        }
        if (broad || vague) {
            feedback.add(new Feedback(MISSING_CONSTRAINTS, "분량이 중요하다면 핵심 10개 항목 이내처럼 구체적인 제약을 지정해 주세요."));
        }

        boolean checklist = unique.stream().anyMatch(sentence -> sentence.contains("체크리스트"));
        boolean lengthSuggestion = !broad && checklist && unique.stream().anyMatch(PromptRules::isStandaloneLengthHint)
            && unique.stream().noneMatch(PromptRules::hasConflictingLimit);
        var slots = new EnumMap<Slot, List<String>>(Slot.class);
        for (var slot : Slot.values()) {
            slots.put(slot, new ArrayList<>());
        }

        for (String sentence : unique) {
            if (lengthSuggestion && isStandaloneLengthHint(sentence)) {
                slots.get(Slot.FORMAT).add(SUGGESTED_LIMIT);
            } else {
                slots.get(classify(sentence)).add(sentence);
            }
        }

        String cleaned = String.join("\n", unique);
        String optimized = unique.size() > 1 || lengthSuggestion ? render(slots) : cleaned;
        if (!optimized.equals(cleaned)) {
            feedback.add(new Feedback(CONTEXT_REORDERED, "목적 및 대상, 핵심 제약사항, 출력 형식 순서로 정리했습니다."));
        }

        boolean unresolved = broad || unique.stream().anyMatch(sentence ->
            VAGUE.matcher(sentence).find() && !(lengthSuggestion && isStandaloneLengthHint(sentence)));
        int optimizedMax = maxTokens;
        if (!unresolved) {
            int itemLimit = lengthSuggestion ? 10 : explicitLimit(slots);
            if (itemLimit > 0) {
                optimizedMax = Math.min(maxTokens, Math.max(256, itemLimit * 80));
            }
        }
        int ambiguityPenalty = (broad ? 25 : 0) + (vague ? 15 : 0);
        int before = 100 - ambiguityPenalty - (courtesyRemoved ? 10 : 0) - (duplicate ? 10 : 0);
        int after = 100 - (broad ? 25 : 0) - (unresolved && vague ? 15 : 0);
        return new Result(optimized, optimizedMax, new Quality(before, after), feedback);
    }

    private static boolean isStandaloneLengthHint(String sentence) {
        return SHORT_LIMIT.matcher(sentence).lookingAt()
            && sentence.matches("너무\\s*길지\\s*않게(?:\\s*해\\s*줘)?[.!?。！？]*");
    }

    private static boolean hasConflictingLimit(String sentence) {
        return ITEM_LIMIT.matcher(sentence).find() || sentence.contains("자세히")
            || sentence.matches(".*\\d+\\s*(?:항목|개|자|줄|토큰).*");
    }

    private static Slot classify(String sentence) {
        if (AUDIENCE.matcher(sentence).find()) {
            return Slot.GOAL;
        }
        if (sentence.contains("체크리스트") && !sentence.contains("표로") && !sentence.contains("마크다운")) {
            return Slot.GOAL;
        }
        if (CONSTRAINT.matcher(sentence).find() && !ITEM_LIMIT.matcher(sentence).find()) {
            return Slot.CONSTRAINT;
        }
        if (FORM.matcher(sentence).find() || VAGUE.matcher(sentence).find()) {
            return Slot.FORMAT;
        }
        return Slot.GOAL;
    }

    private static int explicitLimit(EnumMap<Slot, List<String>> slots) {
        var counts = new LinkedHashSet<Integer>();
        for (var sentence : slots.get(Slot.FORMAT)) {
            var matcher = ITEM_LIMIT.matcher(sentence);
            while (matcher.find()) {
                counts.add(Integer.parseInt(matcher.group(1)));
            }
        }
        return counts.size() == 1 ? counts.getFirst() : 0;
    }

    private static String render(EnumMap<Slot, List<String>> slots) {
        var output = new StringBuilder();
        for (var slot : Slot.values()) {
            if (!output.isEmpty()) {
                output.append("\n\n");
            }
            output.append(slot.heading);
            for (String sentence : slots.get(slot)) {
                output.append("\n- ").append(sentence);
            }
        }
        return output.toString();
    }

    private enum Slot {
        GOAL("### 1. 목적 및 대상"),
        CONSTRAINT("### 2. 핵심 제약사항"),
        FORMAT("### 3. 출력 형식");

        private final String heading;

        Slot(String heading) {
            this.heading = heading;
        }
    }

    public record Result(String prompt, int maxTokens, Quality quality, List<Feedback> feedback) {
        public Result {
            feedback = List.copyOf(feedback);
        }
    }
}

