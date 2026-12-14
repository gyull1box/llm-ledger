package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.FeedbackType.*;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.time.LocalTime;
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
    private static final Pattern CONSTRAINT = Pattern.compile("반드시|필수|꼭|영업일|제외|이내|제한|금지|이하|이상|충돌|겹치|정합성|신경|길이|분량");
    private static final Pattern AUDIENCE = Pattern.compile("읽을|볼\\s*거|볼거|대상|독자");
    private static final Pattern ITEM_LIMIT = Pattern.compile("(\\d{1,3})\\s*(?:개\\s*)?항목\\s*(?:이내|이하)");
    private static final Pattern FAST_ROUTE = Pattern.compile(
        "^(?:(?:집에\\s*가고\\s*싶다|빨리\\s*가고\\s*싶다)[.!]\\s*)*"
            + "(?<time>(?:오전|오후)\\s*\\d{1,2}시(?:\\s*\\d{1,2}분)?)\\s*(?:에\\s*)?퇴근(?:인데|하고)\\s*"
            + "(?:여긴|여기는|현재\\s*위치는)\\s*(?<origin>[^.!?\\r\\n]{1,80}?)(?:이고|이고요)[,\\s]*"
            + "(?:집은|도착지는)\\s*(?<destination>[^.!?\\r\\n]{1,80}?)(?:임|이야|입니다)[.,\\s]*"
            + "(?:어떻게\\s*해야\\s*)?가장\\s*빨리\\s*갈\\s*수\\s*있(?:나|을까|나요)[.!?]?$");
    private static final Pattern DIRECT_ROUTE = Pattern.compile(
        "^(?<origin>[^.!?\\r\\n]{1,80}?)에서\\s*(?<destination>[^.!?\\r\\n]{1,80}?)까지\\s*"
            + "(?:가는\\s*)?(?:가장\\s*)?빠른\\s*(?:이동\\s*)?경로(?:를)?\\s*(?:추천|알려)\\s*(?:해\\s*줘|줘)[.!?]?$");
    private static final Pattern CLOCK = Pattern.compile("(오전|오후)\\s*(\\d{1,2})시(?:\\s*(\\d{1,2})분)?");
    private static final Pattern EXPLICIT_FORMAT = Pattern.compile(
        "표(?:로|\\s*형식)|마크다운|목록|불릿|JSON|CSV|출력\\s*형식|\\d+\\s*(?:줄|항목|자|개|토큰)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE = Pattern.compile("해결\\s*코드|에러|오류|원인|버그|안\\s*돼요|트러블슈팅|중복\\s*실행|리뷰|코드|왜");
    private static final Pattern DRAFT = Pattern.compile("초안|문자|메일|안내문|작성|기획");
    private static final Pattern LEADING_NOISE = Pattern.compile(
        "^(?:(?:안녕하세요|오늘도\\s*고생이\\s*많으십니다|너무\\s*급해서요|아\\s*진짜\\s*왜\\s*이러지|아\\s*그리고)[\\s.!?。！？,]+)+");
    private static final Pattern PROTECTED_TOKEN = Pattern.compile("<[A-Z_]+_[0-9]+>");
    private static final Pattern SUMMARY = Pattern.compile("요약|정리|핵심|체크리스트|리스트");
    private static final Pattern OPTIONS = Pattern.compile("경로|빠른|비교|추천|방법|선택|장단점");
    private static final String CONCISE = "답변 범위: 불필요한 서론 없이 핵심 결론만 간결하게 제시";
    private static final String RANKED_OPTIONS =
        "구성: 우선순위별 핵심 요약 리스트 (최대 3개 안, 항목별 예상 소요 시간/비용 및 핵심 근거 포함)";
    private static final String SUGGESTED_LIMIT = "핵심 10개 항목 이내로 작성해줘.";
    private static final int CONCISE_REFUND_GUIDE_MAX_TOKENS = 640;

    public Result analyze(String original, int maxTokens) {
        return analyze(original, maxTokens, true);
    }

    public Result compact(String original, int maxTokens) {
        return analyze(original, maxTokens, false);
    }

    private Result analyze(String original, int maxTokens, boolean enrich) {
        var feedback = new ArrayList<Feedback>();
        // Protected code and quoted literals retain their source layout.
        if (original.indexOf(96) >= 0 || original.contains("\"") || original.contains("“") || original.contains("‘")) {
            return new Result(original, maxTokens, new Quality(100, 100), List.of());
        }
        if (original.startsWith(Slot.GOAL.heading) && original.contains(Slot.CONSTRAINT.heading)
                && original.contains(Slot.FORMAT.heading)) {
            return new Result(original, maxTokens, new Quality(100, 100), List.of());
        }
        var route = FAST_ROUTE.matcher(original.strip());
        if (route.matches()) {
            String time = route.group("time");
            return routePrompt(route.group("origin"), route.group("destination"), time, maxTokens);
        }
        var directRoute = DIRECT_ROUTE.matcher(original.strip());
        if (directRoute.matches()) {
            return routePrompt(directRoute.group("origin"), directRoute.group("destination"), null, maxTokens);
        }
        var unique = new ArrayList<String>();
        var seen = new LinkedHashSet<String>();
        boolean courtesyRemoved = false;
        boolean duplicate = false;
        for (String raw : SENTENCES.split(original.strip())) {
            String sentence = raw.strip();
            boolean protectedContent = PROTECTED_TOKEN.matcher(sentence).find();
            sentence = LEADING_NOISE.matcher(sentence).replaceFirst("");
            if (!protectedContent) {
                sentence = COURTESY.matcher(sentence).replaceAll("").strip();
                sentence = HEDGE.matcher(sentence).replaceFirst("해줘.");
            }
            courtesyRemoved |= !sentence.equals(raw.strip());
            if (!sentence.isBlank()) {
                if (seen.add(sentence) || protectedContent) {
                    unique.add(sentence);
                } else {
                    duplicate = true;
                }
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
        boolean explicitFormat = EXPLICIT_FORMAT.matcher(cleaned).find() || lengthSuggestion;
        boolean architectureRequest = PromptDetails.requestsArchitecture(cleaned);
        var intent = classifyIntent(cleaned, architectureRequest);
        String defaultFormat = null;
        if (!explicitFormat && (enrich || architectureRequest)) {
            defaultFormat = architectureRequest ? PromptDetails.ARCHITECTURE_FORMAT : intent.format;
        }
        boolean structured = unique.size() > 1 || lengthSuggestion || defaultFormat != null || explicitFormat
            || PromptDetails.hasTechnicalDetails(cleaned);
        boolean conciseRefundGuide = false;
        if (structured) {
            var goals = List.copyOf(slots.get(Slot.GOAL));
            var audience = goals.stream().filter(goal -> AUDIENCE.matcher(goal).find()).toList();
            var objectives = goals.stream().filter(goal -> !audience.contains(goal)).toList();
            var details = PromptDetails.extract(cleaned, objectives, unique, intent.title, architectureRequest);
            var conditions = slots.get(Slot.CONSTRAINT);
            conditions.removeIf(condition -> details.represented().contains(condition) || details.constraints().stream()
                .anyMatch(extracted -> extracted.endsWith(": " + condition)));
            conditions.replaceAll(PromptDetails::requirement);
            conditions.addAll(0, details.constraints());
            for (String goal : objectives) {
                if (!details.represented().contains(goal) && conditions.stream().noneMatch(condition -> condition.endsWith(goal))) {
                    conditions.add("요청 맥락: " + goal);
                }
            }
            slots.get(Slot.GOAL).clear();
            slots.get(Slot.GOAL).add(details.refundGuide() ? details.purpose() : "목적: " + details.purpose());
            audience.forEach(goal -> slots.get(Slot.GOAL).add("대상: " + goal));
            slots.get(Slot.FORMAT).removeAll(details.represented());
            boolean concise = !hasExplicitDetail(cleaned);
            if (concise) {
                conditions.add(details.refundGuide() ? PromptDetails.REFUND_FOCUS : CONCISE);
            }
            String context = timeContext(cleaned);
            if (context != null && OPTIONS.matcher(cleaned).find()) {
                conditions.add(context);
            }
            if (details.refundGuide() && !explicitFormat) {
                slots.get(Slot.FORMAT).add(PromptDetails.REFUND_FORMAT);
                conciseRefundGuide = concise;
            } else if (defaultFormat != null) {
                slots.get(Slot.FORMAT).add(defaultFormat);
            }
        }
        String optimized = structured ? render(slots, enrich) : cleaned;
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
            } else if (conciseRefundGuide && unique.stream().noneMatch(PromptRules::hasConflictingLimit)) {
                // Leave room for the comparison and code example in the three-part format.
                optimizedMax = Math.min(maxTokens, CONCISE_REFUND_GUIDE_MAX_TOKENS);
            }
        }
        int ambiguityPenalty = (broad ? 25 : 0) + (vague ? 15 : 0);
        int before = 100 - ambiguityPenalty - (courtesyRemoved ? 10 : 0) - (duplicate ? 10 : 0);
        int after = 100 - (broad ? 25 : 0) - (unresolved && vague ? 15 : 0);
        return new Result(optimized, optimizedMax, new Quality(before, after), feedback);
    }

    private static Result routePrompt(String origin, String destination, String time, int maxTokens) {
        var constraints = new ArrayList<String>();
        if (time != null) {
            constraints.add("출발 시각: " + (normalizedTime(time).isEmpty() ? time : normalizedTime(time) + " (" + time + ")") + " 퇴근 후");
            constraints.add(timeContext(time + " 퇴근"));
        }
        constraints.add(CONCISE);
        String optimized = """
            ### 1. 목적 및 대상
            - 목적: 가장 빠른 이동 경로 추천
            - 출발지: %s
            - 도착지: %s

            ### 2. 핵심 제약사항 (필수 반영)
            - %s

            ### 3. 출력 형식
            - %s
            """.formatted(origin.strip(), destination.strip(), String.join("\n- ", constraints), RANKED_OPTIONS).strip();
        return new Result(optimized, maxTokens, new Quality(90, 100),
            List.of(new Feedback(CONTEXT_REORDERED, "이동 목적과 출발·도착 조건을 추출했습니다.")));
    }

    private static Intent classifyIntent(String text, boolean architectureRequest) {
        if (architectureRequest) {
            return Intent.GENERATION_DRAFT;
        }
        if (CODE.matcher(text).find()) {
            return Intent.ANALYSIS_DEBUG;
        }
        if (DRAFT.matcher(text).find()) {
            return Intent.GENERATION_DRAFT;
        }
        if (SUMMARY.matcher(text).find()) {
            return Intent.SUMMARY_EXTRACT;
        }
        return OPTIONS.matcher(text).find() ? Intent.COMPARISON_DECISION : Intent.GENERATION_DRAFT;
    }

    private enum Intent {
        ANALYSIS_DEBUG("원인 분석 및 해결 방안 도출", "구성: 1) 발생 원인 요약 → 2) 대안별 트레이드오프 비교 → 3) 해결 코드/조치 방안"),
        COMPARISON_DECISION("비교 및 추천", RANKED_OPTIONS),
        SUMMARY_EXTRACT("핵심 요약", "구성: 핵심 요약 불릿 포인트 (최대 5개 항목)"),
        GENERATION_DRAFT("초안 작성", "구성: 즉시 활용 가능한 초안 1건 (핵심 전달 사항 3~4문장 이내)");

        private final String title;
        private final String format;

        Intent(String title, String format) {
            this.title = title;
            this.format = format;
        }
    }

    private static boolean hasExplicitDetail(String text) {
        return text.contains("자세히") || text.contains("상세히") || text.contains("상세하게");
    }

    private static String timeContext(String text) {
        String time = normalizedTime(text);
        String clock = time.isEmpty() ? "" : " (" + time + ")";
        if (text.contains("퇴근")) return "혼잡도: 퇴근 시간대" + clock + "의 교통 정체와 혼잡도 고려";
        if (text.contains("출근")) return "혼잡도: 출근 시간대" + clock + "의 교통 정체와 혼잡도 고려";
        if (text.contains("점심")) return "혼잡도: 점심 시간대" + clock + "에 혼잡도가 달라질 수 있음을 고려";
        return time.isEmpty() ? null : "시간대: " + time + " 기준의 교통과 혼잡도 고려";
    }

    private static String normalizedTime(String text) {
        var clock = CLOCK.matcher(text);
        if (!clock.find()) {
            return "";
        }
        int hour = Integer.parseInt(clock.group(2));
        int minute = clock.group(3) == null ? 0 : Integer.parseInt(clock.group(3));
        if (hour < 1 || hour > 12 || minute > 59) {
            return "";
        }
        return LocalTime.of(hour % 12 + (clock.group(1).equals("오후") ? 12 : 0), minute).toString();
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

    private static String render(EnumMap<Slot, List<String>> slots, boolean enrich) {
        var output = new StringBuilder();
        for (var slot : Slot.values()) {
            if (!output.isEmpty()) {
                output.append("\n\n");
            }
            output.append(slot.heading);
            if (slot == Slot.CONSTRAINT) output.append(" (필수 반영)");
            for (String sentence : slots.get(slot)) {
                String label = switch (slot) {
                    case GOAL -> "";
                    case CONSTRAINT -> "조건";
                    case FORMAT -> "형식";
                };
                output.append("\n- ").append(!enrich || label.isEmpty() || sentence.startsWith("1)")
                        || sentence.equals(PromptDetails.REFUND_FOCUS) || sentence.matches("^[가-힣 ]{1,12}: .*")
                        ? "" : label + ": ")
                    .append(sentence);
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

