package com.example.llmledger.domain.preflight;

import java.util.Optional;
import java.util.regex.Pattern;

/** A choice needs an explicit question. A conjunction alone can describe connected systems. */
record ComparisonQuestion(String use, String alternatives, String inlineCriteria) {
    private static final Pattern CHOICE = Pattern.compile(
        "\\s+중(?:에서|에)?\\s*(?:어떤|어느|뭐)(?:\\s*(?:게|걸|것이|것을|쪽이|쪽을|방식[을이]?))?\\s*"
            + "(?:(?:선택|적용|사용|도입|채택)(?:하면|해야|하는\\s*게)\\s*)?"
            + "(?:맞을|좋을|나을|적합할|유리할|알맞을|할)(?:지|까)"
            + "\\s*(?:고민(?:이에요|입니다|이네요|중입니다)?)?\\s*요?[.!?。！？]*$");
    private static final Pattern USE = Pattern.compile(
        "^(.{1,90})(?:할\\s*때|하는\\s*경우|\\s+시|에서|에|용으로)\\s+");
    private static final Pattern JOIN = Pattern.compile("(?:이랑|랑|와|과|\\s+vs\\.?)\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern METHOD = Pattern.compile("\\s+방식$");
    private static final Pattern INLINE = Pattern.compile(
        "(?:의?\\s+장단점[을를]?\\s+(.{1,90}?)[을를]?\\s*(?:기준으로|관점에서)"
            + "|\\s+중(?:에서|에)\\s+([^.!?]{1,90}?)[을를]?)\\s*"
            + "(?:(?:표|테이블|목록|리스트)로\\s*)?비교(?:해서\\s*(?:표|테이블|목록|리스트)로\\s*(?:깔끔하게\\s*)?정리)?"
            + "(?:해\\s*(?:줘요?|주세요))?[.!?。！？]*$");
    private static final Pattern RECOMMENDATION = Pattern.compile(
        "의?\\s+장단점[을를]?\\s*비교(?:해서|하고)\\s+(.{1,60}?)에\\s+어떤\\s*(?:걸|것을|방식을)\\s*"
            + "(?:쓰는|사용하는|적용하는)\\s*게\\s*좋을지\\s*추천해\\s*(?:줘요?|주세요)[.!?]*$");
    private static final Pattern ACTIONS = Pattern.compile(
        "^(.{1,60}?)[을를]\\s+(.{1,40}?)지\\s+(.{1,40}?)지\\s+"
            + "(?:결정|선택|고민)(?:해야\\s*(?:합니다|해요)|입니다|중입니다)[.!?]*$");
    private static final Pattern CRITERIA = Pattern.compile(
        "^(.{1,90}?)(?:[을를]?\\s*(?:관점에서|기준으로)\\s*(?:(?:장단점[을도]?|두\\s*(?:방법|방안|선택지)[을를]?)\\s*)?(?:비교|분석|차이)(?:해서|하고)?"
            + "|[이가]?\\s*비교\\s*기준(?:입니다|이에요|이다)?)$");
    private static final Pattern SEPARATOR = Pattern.compile("(?:이랑|랑|와|과|\\s+및|[,，])\\s+");

    static Optional<ComparisonQuestion> parse(String sentence) {
        var actions = ACTIONS.matcher(sentence);
        if (actions.matches()) {
            return actionNoun(actions.group(2)).flatMap(first -> actionNoun(actions.group(3))
                .map(second -> new ComparisonQuestion(actions.group(1), first + " vs " + second, "")));
        }
        var question = CHOICE.matcher(sentence);
        String criteria = "";
        String target = "";
        if (!question.find()) {
            question = INLINE.matcher(sentence);
            if (question.find()) {
                String fields = question.group(1) == null ? question.group(2) : question.group(1);
                // A follow-up choice question has its own use case and criteria, not one flat list.
                if (fields.matches(".*(?:어떤|어느|좋을지|나을지|장단점).*")) return Optional.empty();
                criteria = SEPARATOR.matcher(fields.strip()).replaceAll(", ");
            } else {
                question = RECOMMENDATION.matcher(sentence);
                if (!question.find()) return Optional.empty();
                target = question.group(1);
            }
        }
        String names = sentence.substring(0, question.start()).strip();
        var use = USE.matcher(names);
        String topic = "";
        if (use.find()) {
            topic = use.group(1).strip().replaceFirst("[을를]\\s+([가-힣]{2,8})$", " $1");
            names = names.substring(use.end());
        }
        if (!target.isBlank()) {
            topic = target + (topic.isBlank() ? "" : "의 " + topic);
        }
        String[] pair = JOIN.split(names, -1);
        if (pair.length != 2 || pair[0].isBlank() || pair[1].isBlank()) {
            return Optional.empty();
        }
        String first = METHOD.matcher(pair[0].strip()).replaceFirst("");
        String second = METHOD.matcher(pair[1].strip()).replaceFirst("");
        return Optional.of(new ComparisonQuestion(topic, first + " vs " + second, criteria));
    }

    private static Optional<String> actionNoun(String verb) {
        if (verb.endsWith("을") && verb.length() > 1) {
            return Optional.of(verb.substring(0, verb.length() - 1) + "기");
        }
        // In a Hangul syllable the eighth of the 28 final consonant slots is ㄹ (할지 → 하기).
        char last = verb.charAt(verb.length() - 1);
        if (last < '가' || last > '힣' || (last - '가') % 28 != 8) {
            return Optional.empty();
        }
        return Optional.of(verb.substring(0, verb.length() - 1) + (char) (last - 8) + "기");
    }

    String purpose(String intent) {
        if (use.isEmpty()) {
            return "선택지별 장단점 " + intent;
        }
        return use + (use.endsWith("방식") ? " " : " 방식 ") + intent;
    }

    static Optional<String> criteria(String clause) {
        var matcher = CRITERIA.matcher(clause);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return Optional.of(SEPARATOR.matcher(matcher.group(1).strip()).replaceAll(", "));
    }
}
