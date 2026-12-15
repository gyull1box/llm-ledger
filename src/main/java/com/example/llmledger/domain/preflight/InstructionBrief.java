package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

/** Recover from a failed goal/constraint split using the independently parsed imperative clauses. */
record InstructionBrief(ExecutionBrief brief, List<String> data) {
    static final Pattern INCLUDE = Pattern.compile(
        "^(.+?)(?:[을를])?\\s+(?:꼭\\s*|반드시\\s*)?(?:넣어|포함해|반영해|명시해)서\\s+(.+)$");
    private static final Pattern OUTPUT = Pattern.compile(
        "^(.+?)[을를]?\\s+(표|목록|리스트|불릿|JSON|(?:\\d+|한|두|세)\\s*(?:자|줄|문장|항목|개)(?:\\s*(?:이내|이하|이상))?)(?:으)?로\\s+(\\S+)$");
    private static final Pattern FORMAT_REQUEST = Pattern.compile("^(.+?)\\s*부탁(?:해요|합니다|드려요|드립니다)$");
    static final Pattern CHOICE = Pattern.compile(
        "(?:어느\\s*(?:쪽|것)|어떤\\s*(?:게|것)|무엇|뭐)[이가]?\\s*(?:나을|좋을|적합할|유리할)까요$");
    private static final Pattern DECLARATIVE = Pattern.compile("([가-힣&&[^잖]])(?:습니다|어요|아요)$");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)*");

    InstructionBrief {
        data = List.copyOf(data);
    }

    static Optional<InstructionBrief> from(PromptRules.Classified classified) {
        var list = classified.instructions();
        if (list.tasks().isEmpty() || list.missingSource()) return Optional.empty();
        var context = new ArrayList<String>();
        var constraints = new ArrayList<>(list.restrictions());
        var tasks = new ArrayList<String>();
        var data = new ArrayList<String>();
        for (String value : list.context()) {
            if (InstructionList.isData(value)) {
                data.add(value);
                continue;
            }
            var format = FORMAT_REQUEST.matcher(value);
            if (format.matches()) {
                constraints.add(format.group(1).replace("별로 ", "별 ") + " 작성");
                continue;
            }
            var choice = CHOICE.matcher(value);
            if (choice.find()) {
                constraints.addAll(choiceLimits(value.substring(0, choice.start())));
                continue;
            }
            String fact = nominal(value);
            if (!fact.isBlank()) context.add(fact);
        }
        for (String task : list.tasks()) {
            var include = INCLUDE.matcher(task);
            if (include.matches()) {
                String required = include.group(1).replaceFirst("수 있다는 (?:점|사실)$", "수 있음")
                    .replaceFirst("수 없다는 (?:점|사실)$", "수 없음");
                constraints.add("필수 포함: " + nominal(required));
                task = include.group(2);
            }
            var output = OUTPUT.matcher(task);
            if (output.matches()) {
                constraints.add("출력 기준: " + output.group(2));
                task = output.group(1) + " " + output.group(3);
            }
            tasks.add(task);
        }
        if (context.isEmpty() && data.isEmpty() && constraints.isEmpty()) return Optional.empty();
        String role = switch (classified.intent()) {
            case ANALYSIS_DEBUG -> "문제 분석 담당자";
            case COMPARISON_DECISION -> "대안 비교 및 평가 담당자";
            case GENERATION_DRAFT -> "문안 작성 담당자";
            case SUMMARY_EXTRACT -> "자료 정리 및 검토 담당자";
        };
        String type = tasks.getFirst().substring(tasks.getFirst().lastIndexOf(' ') + 1);
        var brief = new ExecutionBrief(role, context, String.join(" → ", tasks), constraints,
            type + " · 작업, 배경 및 적용 조건 구분");
        if (brief.markdown().lines().anyMatch(NounPhraseNormalizer::unresolved)) return Optional.empty();
        var candidate = new InstructionBrief(brief, data);
        String input = classified.prepared().prose();
        String output = candidate.markdown();
        if (rule("prompt.protected-token").matcher(input).results().anyMatch(m -> !output.contains(m.group()))
                || NUMBER.matcher(input).results().anyMatch(m -> !output.contains(m.group()))) return Optional.empty();
        return Optional.of(candidate);
    }

    static List<String> choiceLimits(String prefix) {
        var constraints = new ArrayList<String>();
        String when = prefix.strip()
            .replaceFirst("[을를]\\s+([가-힣]+)하면$", " $1 시")
            .replaceFirst("([가-힣]+)하면$", "$1 시");
        for (String part : when.split("(?<=야)\\s+하는데\\s+")) {
            String condition = part.replaceFirst("([가-힣]+)해야$", "$1 필수")
                .replaceFirst("([가-힣]+[아어])야$", "$1야 함");
            if (!condition.isBlank()) constraints.add("선택 조건: " + condition.replaceFirst(" 시$", ""));
        }
        constraints.add("조건 충족 여부를 근거로 대안 추천");
        return List.copyOf(constraints);
    }

    private static String nominal(String clause) {
        String value = clause.replaceFirst("[을를]\\s+(?:골라|선택해|정해)야\\s*(?:해요|합니다|돼요)$", " 선택")
            .replaceFirst("([가-힣]+)야\\s*(?:합니다|해요|돼요)$", "$1야 함")
            .replaceFirst("[을를]\\s+([가-힣]+)하느라\\s+", " $1 작업으로 ");
        value = NounPhraseNormalizer.finish(NounPhraseNormalizer.normalize(value));
        var ending = DECLARATIVE.matcher(value);
        // Consonant-ending stems take 음. Leave ambiguous vowel contractions for clarification.
        if (ending.find() && (ending.group(1).charAt(0) - '가') % 28 != 0)
            return ending.replaceFirst("$1음");
        return value;
    }

    String summary() {
        return brief.summary();
    }

    String markdown() {
        return brief.markdown() + (data.isEmpty() ? "" : "\n\n# Input Data\n" + String.join("\n", data));
    }
}
