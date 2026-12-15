package com.example.llmledger.domain.preflight;

import java.util.regex.Pattern;
import java.util.List;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

/** Rephrase only presentation preferences. Never invert an exclusion, a policy or a factual negation. */
final class StyleDirective {
    private static final Pattern END = Pattern.compile("[.!?。！？]+$");
    private static final Pattern NEGATIVE = Pattern.compile("(?:지\\s*(?:마|말|않)|안\\s*나게|없이|금지|빼고)");
    private static final String TONE = "어조: ";
    private static final String STYLE = "표현: ";
    private static final List<String> DIMENSIONS = List.of("style.vocabulary", "style.length", "style.structure",
        "style.plain", "style.friendly");

    private StyleDirective() {}

    static boolean isStyle(String directive) {
        return directive.startsWith(TONE) || directive.startsWith(STYLE) || writingPreference(directive);
    }

    static boolean writingPreference(String directive) {
        return DIMENSIONS.stream().anyMatch(key -> key.equals("style.length")
            ? directive.startsWith(text(key).split("%s", 2)[0]) : directive.equals(text(key)));
    }

    static String positive(String input) {
        String phrase = END.matcher(input.strip()).replaceFirst("");
        if (phrase.matches(".*(?:무섭|강경|엄격|강하|단호|경고).*") && phrase.matches(".*(?:친근|친절|부드럽|다정).*"))
            return TONE + "친근한 말투로 지켜야 할 기준을 단호하게 전달";
        if (rule("style.negative").matcher(phrase).find() && !phrase.matches(".*(?:않지|말지|빼지|제외하지|금지하지|쓰지\\s*않지|짧게|줄이지).*")
                && !rule("prompt.protected-token").matcher(phrase).find()) {
            for (String key : DIMENSIONS) {
                if (!rule(key).matcher(phrase).find()) continue;
                var limit = rule("style.character-limit").matcher(phrase);
                if (key.equals("style.length")) {
                    return text(key).formatted(limit.find() ? limit.group(1) : text("style.default-limit"));
                }
                if (!phrase.matches(".*\\d.*")) return text(key);
            }
        }
        if (!NEGATIVE.matcher(phrase).find()) return null;
        if (phrase.matches("^(?:너무\\s*)?(?:어려운\\s*용어|전문\\s*용어|전문적인\\s*표현|어렵게).*"))
            return STYLE + "쉬운 일상어 사용";
        if (phrase.matches("^(?:변명|핑계|책임\\s*회피|무례|불친절|딱딱|기분\\s*나쁘).*"))
            return TONE + "상대의 입장을 존중하는 정중하고 책임감 있는 표현 사용";
        if (phrase.matches("^(?:쿼리|SQL|코드|구조|문장)?\\s*(?:를|는|은|이)?\\s*(?:너무\\s*)?복잡하게\\s*(?:짜|쓰|만들|하)지\\s*마.*"))
            return STYLE + "가독성 높은 간결한 구조 사용";
        return null;
    }
}
