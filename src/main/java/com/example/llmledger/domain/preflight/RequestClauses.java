package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Separate background, requested action and deliverables before assigning semantic slots. */
final class RequestClauses {
    private static final Pattern TRANSITION = Pattern.compile(
        "(?:는데|인데|어서요|아서요|습니다만)[,，]?\\s+"
            + "|(?:설명|정리|요약|분석|검토|작성|비교)해\\s*주고[,，]?\\s+");
    private static final Pattern ACTION = Pattern.compile(
        "(?:설명|분석|수정|정리|작성|요약|점검|확인|검토|제시|추천|비교|포함|안내|구현|제공|추가|제외)해"
            + "|알려|보여|만들어|써\\s*주|부탁|\\b(?:JSON|CSV)으로");
    private static final Pattern EXPLAIN = Pattern.compile(
        "(?:설명해\\s*(?:줘요?|주세요|주고|주실\\s*수\\s*있나요)|(?<=방법[을은]?)\\s*알려\\s*(?:줘요?|주세요))[.!?。！？]*$");
    private static final Pattern EXAMPLE = Pattern.compile(
        "^(?:(?<language>\\S+)\\s+)?코드(?:로도?|의)?\\s*(?:예시|예제|샘플)[을를도]?\\s*"
            + "(?<count>하나|한\\s*개|두\\s*개|세\\s*개|\\d+\\s*개)?\\s*(?:만\\s*)?"
            + "(?:보여|제시해|제공해|작성해|추가해|포함해|만들어)\\s*(?:줘요?|주세요|줄\\s*수\\s*있을까(?:요)?)[.!?。！？]*$");
    private static final Pattern EASY = Pattern.compile("(?:알기\\s*|이해하기\\s*)?쉽게$");

    private RequestClauses() {}

    static List<String> split(String sentence) {
        var parts = new ArrayList<String>();
        var action = ACTION.matcher(sentence);
        int lastAction = -1;
        while (action.find()) {
            lastAction = action.start();
        }
        var boundary = TRANSITION.matcher(sentence);
        int start = 0;
        while (boundary.find() && boundary.end() <= lastAction) {
            String context = sentence.substring(start, boundary.end()).strip().replaceFirst("[,，]$", "");
            parts.add(context);
            start = boundary.end();
        }
        parts.add(sentence.substring(start));
        return parts;
    }

    static Optional<Explanation> explanation(String clause) {
        var action = EXPLAIN.matcher(clause);
        if (!action.find()) {
            return Optional.empty();
        }
        String text = clause.substring(0, action.start()).strip()
            .replaceFirst("^(?:이걸|이를|이\\s*문제를|이\\s*현상을)\\s*(?:해결|개선|방지)하기\\s*위해서?\\s*", "")
            .replaceFirst("^(?:지금|근데|그리고)\\s+", "");
        var easy = EASY.matcher(text);
        boolean simple = easy.find();
        String topic = (simple ? text.substring(0, easy.start()).strip() : text)
            .replaceFirst("[을를]$", "")
            .replaceFirst("[을를]?\\s+(\\S+?)하는\\s+방법$", " $1 방법");
        return Optional.of(new Explanation(topic.isBlank() ? "핵심 내용 설명" : topic + " 설명", simple));
    }

    static Optional<String> example(String clause) {
        var match = EXAMPLE.matcher(clause);
        if (!match.matches()) {
            return Optional.empty();
        }
        String language = switch (match.group("language")) {
            case null -> "";
            case "자바" -> "Java ";
            case "파이썬" -> "Python ";
            case String name -> name + " ";
        };
        String quantity = switch (match.group("count")) {
            case null -> "";
            case "하나" -> " 1개";
            case String count -> " " + count.replaceAll("\\s+", "");
        };
        return Optional.of("형식: " + language + "코드 예시" + quantity);
    }

    record Explanation(String purpose, boolean simple) {}
}
