package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** A stated deliverable outranks keywords in the background. */
record WritingBrief(String goal, List<String> facts, List<String> outputs) {
    private static final Pattern PLAN = Pattern.compile(
        "(?<object>[\\p{L}\\d_-]+)[을를]\\s*(?:쓸|작성할|만들|제작할|보낼)\\s*(?:건데|예정인데|계획인데)[,，]?\\s*");
    private static final Pattern INDEPENDENT = Pattern.compile(
        "(?:^|(?<=[.!?。！？\\n]))\\s*([^.!?\\n]{2,55}?)[을를]?\\s+(?:적어|써|작성해|만들어)\\s*(?:주세요|줘요?)[.!?]*$");
    private static final Pattern BREAK = Pattern.compile(
        "[.?!。！？]+(?:\\s+|$)|\\R+|(?:했는데|하는데|인데|있으니까|이니까|이며|이고|고|주고)[,，]?\\s+(?=(?:[^\\s,]{1,15}\\s+){0,1}[^\\s,]{1,15}[은는]\\s|\\S+\\s+대비|이걸\\s|이를\\s)|(?<=는데),\\s+");
    private static final Pattern FIELD = Pattern.compile("^(.{1,20}?)[은는]\\s+(.+)$");
    private static final Pattern EMPHASIS = Pattern.compile("(?:이걸|이를|이것을)\\s*(?:강조|부각|중점).*$");

    static Optional<WritingBrief> extract(PromptRules.Prepared input) {
        String prose = input.prose();
        var plan = PLAN.matcher(prose);
        if (plan.find()) {
            String before = prose.substring(0, plan.start());
            var emphasis = EMPHASIS.matcher(before);
            boolean emphasize = emphasis.find();
            var facts = fields(emphasize ? before.substring(0, emphasis.start()) : before);
            if (emphasize && !facts.isEmpty()) facts.add("강조점: " + facts.removeLast().replaceFirst("^배경: ", ""));
            var outputs = fields(prose.substring(plan.end()));
            if (!facts.isEmpty() && !outputs.isEmpty()) {
                return Optional.of(new WritingBrief(plan.group("object") + " 작성", facts, outputs));
            }
        }
        var action = INDEPENDENT.matcher(prose);
        if (!action.find() || action.start() == 0 || !PreflightPolicy.rule("prompt.code").matcher(prose.substring(0, action.start())).find()) {
            return Optional.empty();
        }
        String request = action.group(1).strip().replaceFirst("[을를]$", "");
        if (PreflightPolicy.rule("prompt.code").matcher(request).find()) return Optional.empty();
        var facts = new ArrayList<String>();
        for (String part : prose.substring(0, action.start()).split("(?<=는데),?\\s+|(?<=[.?!])\\s+|\\R+")) {
            String value = PromptDetails.requirement(part.replaceFirst("했는데$", " 접수"));
            if (!value.isBlank()) facts.add((part.endsWith("는데") ? "배경: " : PreflightPolicy.rule("detail.symptom").matcher(part).find() ? "문제 현상: " : "배경: ") + value);
        }
        var outputs = new ArrayList<String>();
        outputs.add("구성: 확인된 사실 → 안내 내용 → 다음 조치");
        if (PreflightPolicy.rule("prompt.protected-token").matcher(prose).find()) {
            facts.add("답변 범위: 개인정보 및 내부 인증 정보 노출 금지");
        }
        return Optional.of(new WritingBrief(request + " 작성", facts, outputs));
    }

    private static ArrayList<String> fields(String input) {
        var values = new ArrayList<String>();
        for (String raw : BREAK.split(input.strip())) {
            String clause = raw.strip().replaceFirst("^(?:우리가|저희가|이번에|지금)\\s+", "")
                .replaceFirst("^이번에\\s+", "").replaceFirst("[.,!?]+$", "");
            if (clause.isEmpty()) continue;
            clause = clause.replaceFirst("(?:이?라는|다는)\\s*(?:장점|특징)이?\\s*(?:있으니까|있)?$", "").strip();
            var field = FIELD.matcher(clause);
            boolean named = field.matches();
            String label = named ? field.group(1).replaceFirst("^(?:타겟|타깃|독자)$", "대상") : "배경";
            String value = (named ? field.group(2) : clause)
                .replaceFirst("(?<=\\S)\\s*뽑아(?:주)?$", "")
                .replaceFirst("(?:너무\\s*)?길지\\s*않게$", "간결하게 작성")
                .replaceFirst("(.+)하고\\s*싶게$", "$1 유도")
                .replaceFirst("적이$", "적")
                .replaceFirst("(.+?)[이가]\\s+([가-힣]{1,10})적$", "$1의 $2성")
                .replaceFirst("([가-힣]+)하는데$", "$1")
                .replaceFirst("([가-힣]+)[을를]\\s+([가-힣]+)$", "$1 $2");
            values.add(label + ": " + PromptDetails.requirement(value));
        }
        return values;
    }

    WritingBrief {
        facts = List.copyOf(facts);
        outputs = List.copyOf(outputs);
    }
}
