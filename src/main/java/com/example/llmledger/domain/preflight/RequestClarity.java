package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

import java.util.HashMap;
import java.util.List;

/** Conservative confidence checks. Never silently correct a user's spelling or choose between competing limits. */
final class RequestClarity {
    private RequestClarity() {}

    static boolean inconsistent(List<String> clauses) {
        boolean plain = false, decorated = false;
        var minimum = new HashMap<String, Integer>();
        var maximum = new HashMap<String, Integer>();
        var polarity = new HashMap<String, Boolean>();
        for (String clause : clauses) {
            for (String segment : clause.split("[,，;]|(?<=말고)\\s+")) {
                var inclusion = INCLUSION.matcher(segment.strip());
                if (inclusion.matches()) {
                    String item = inclusion.group(1).strip()
                        .replaceFirst("(?<=[을를은는])\\s+\\S+에(?:서)?$", "")
                        .replaceFirst("[은는을를]$", "");
                    boolean required = inclusion.group(2).matches("제외|빼")
                        == segment.matches(".*(?:지\\s*마|지\\s*말|금지).*");
                    for (var entry : polarity.entrySet()) {
                        if (entry.getValue() == required) continue;
                        String other = entry.getKey();
                        if (item.equals(other) || item.endsWith(" " + other) || other.endsWith(" " + item)) return true;
                    }
                    polarity.put(item, required);
                }
                if (!rule("style.plain").matcher(segment.strip()).find()) continue;
                if (rule("style.negative").matcher(segment).find()) plain = true;
                else if (rule("style.include").matcher(segment).find()) decorated = true;
                if (plain && decorated) return true;
            }
            if (!clause.matches("^(?:분량[은는:]?\\s*)?(?:최대|최소|\\d+).*")) {
                minimum.clear();
                maximum.clear();
            }
            var match = rule("check.bound").matcher(clause);
            while (match.find()) {
                String unit = match.group(3);
                int value = Integer.parseInt(match.group(2));
                if ("최소".equals(match.group(1)) || "이상".equals(match.group(4)) || "초과".equals(match.group(4))) {
                    minimum.merge(unit, value + ("초과".equals(match.group(4)) ? 1 : 0), Math::max);
                }
                if ("최대".equals(match.group(1)) || "이하".equals(match.group(4)) || "이내".equals(match.group(4))
                        || "미만".equals(match.group(4))) {
                    maximum.merge(unit, value - ("미만".equals(match.group(4)) ? 1 : 0), Math::min);
                }
                if (minimum.getOrDefault(unit, 0) > maximum.getOrDefault(unit, Integer.MAX_VALUE)) return true;
            }
        }
        return false;
    }

    private static final java.util.regex.Pattern INCLUSION = java.util.regex.Pattern.compile(
        "^(.+?)\\s+(?:꼭\\s*|반드시\\s*)?(포함|제외|넣|빼|추가|명시)(?:해|어|하지|지|고|하고)?\\s*"
            + "(?:말고|마세요|마라|마|말아\\s*주세요|줘요?|주세요|필수|금지)?[.!?]*$");

    static boolean onlyRestrictions(List<String> clauses) {
        return !clauses.isEmpty() && clauses.stream().flatMap(c -> java.util.Arrays.stream(c.split("[,，;]")))
            .allMatch(c -> INCLUSION.matcher(c.strip()).matches() || StyleDirective.positive(c) != null);
    }

    static boolean uncertain(PromptRules.Classified classified) {
        var prepared = classified.prepared();
        String prose = prepared.prose();
        if (rule("prompt.heading").matcher(prose).find() || prose.contains("{")) return false;
        boolean action = classified.creation().action() || classified.context().requested() || classified.instructions().structured()
            || classified.focus().hasOutcome() || classified.architecture();
        for (String sentence : prepared.sentences()) {
            String clause = sentence.replaceFirst("[.!?。！？]+$", "").strip();
            if (rule("check.unresolved").matcher(clause).find()) return true;
            boolean ending = rule("check.action-tail").matcher(sentence).find();
            if (!ending && rule("check.typo").matcher(clause).find() && !classified.creation().action() && !classified.instructions().structured()
                    && !rule("ask.action").matcher(sentence.replaceAll("\\s+", "")).find()
                    && !clause.matches(".*(?:습니다|합니다|입니다|했어요|돼요|해요|해서요|있어요|되네요|하는데|하세요|니까|하고|하죠)$")) {
                return true;
            }
            action |= rule("check.request").matcher(sentence).find()
                || rule("prompt.code").matcher(sentence).find() || rule("prompt.explicit-comparison").matcher(sentence).find()
                || rule("prompt.options").matcher(sentence).find() || rule("detail.symptom").matcher(sentence).find();
        }
        return !action;
    }
}
