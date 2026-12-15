package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

/** Separate directives from data before trying to pick a single goal. */
record InstructionList(List<String> tasks, List<String> restrictions, List<String> context, boolean missingSource, boolean chained) {
    private static final Pattern LINK = Pattern.compile(
        "(?<=(?:주고|말고|빼고|없이|하고|금지|제외))[,，]?\\s+|[,，;]\\s*|\\s*\\R\\s*");
    private static final Pattern NEGATIVE = Pattern.compile(
        "(?:하지|지)\\s*(?:말(?:고|아(?:\\s*주세요|\\s*줘)?|아야\\s*해요)|마(?:세요|요)?|않(?:게|도록|아야\\s*함))$"
        + "|(?:금지|불가|빼고|없이|제외(?:해\\s*(?:주세요|줘))?|빼\\s*(?:주세요|줘))$");
    private static final Pattern SOURCE = Pattern.compile("^(?:원문|본문|자료|입력|데이터|출처)\\s*[:：]\\s*(.+)$");
    // Keep delimited observations intact, including qualifiers in parentheses.
    private static final Pattern MEASUREMENTS = Pattern.compile(
        "^(?:[^,，;\\s]+\\s+[-+]?\\d+(?:\\.\\d+)?[%a-zA-Z가-힣]*(?:\\([^)]*\\))?\\s*[,，;]\\s*)+"
        + "[^,，;\\s]+\\s+[-+]?\\d+(?:\\.\\d+)?[%a-zA-Z가-힣]*(?:\\([^)]*\\))?$");

    static boolean isData(String value) {
        return SOURCE.matcher(value).matches() || MEASUREMENTS.matcher(value).matches();
    }
    private static final Pattern REFERRED = Pattern.compile(
        "(?:^|\\s)(?:(?:이|그|해당|첨부한?|아래|위|이전|다음)\\s+[가-힣A-Za-z0-9_-]+|(?:이|그|저)(?:거|것|걸)[을를]?)"
        + "\\s*(?:(?:잘|적당히|트렌디하게|좀|[가-힣]{1,10}(?:게|히|로|로만)|"
        + "(?:\\d+|한|두|세|네|다섯)\\s*(?:문장|자|줄|개|항목|단락)(?:\\s*이내)?(?:으로|로|로만|씩)?)\\s+){0,3}"
        + "(?:요약|번역|분석|정리|검토|추출|교정|검사|첨삭)");
    private static final Pattern PREFERENCE = Pattern.compile("(?<!\\S)(잘|적당히|깔끔하게|트렌디하게)\\s*$");
    private static final Pattern PRESENTATION_ONLY = Pattern.compile(
        "^(?:(?:[가-힣]{1,6}(?:게|히)|잘|[0-9]+\\s*(?:자|문장|줄)(?:으?로)?|(?:표|목록|불릿|JSON)(?:으)?로)\\s+)+"
            + "(?:작성|정리|요약|추출|분석|비교|설명|제작|생성|출력)$");

    boolean lacksSubject() {
        return !tasks.isEmpty() && tasks.stream().allMatch(t -> PRESENTATION_ONLY.matcher(t).matches())
            && context.stream().allMatch(c -> rule("create.cosmetic").matcher(c).find() || rule("style.field").matcher(c).matches());
    }

    static boolean refersToSource(String text) {
        return REFERRED.matcher(text).find();
    }
    private static final Pattern VERB = Pattern.compile(
        "(?:(?<verb>번역|요약|정리|추출|분석|비교|검토|작성|생성|제작|설명|추천|수정|점검|공지|안내|전달|발송|공유|제시|출력)해|(?<extract>뽑아)|만들어|써)"
        + "\\s*(?:주고|줘요?|주세요|줄래요?|주시고|주실래요)$");
    private static final Pattern PARTICLE = Pattern.compile("[은는을를]$");
    private static final Pattern SOURCE_PREFIX = Pattern.compile(
        "^(?:(?:이거|이를|그것|위\\s*내용)(?:을|를)?\\s*(?:바탕|기반)으로|그다음|그리고)\\s*");
    private static final Pattern LAST = Pattern.compile("(?:까지|도)?\\s*(?:한\\s*번에\\s*)?(?:모두|다|전부)?$");

    static InstructionList parse(PromptRules.Prepared input) {
        var tasks = new LinkedHashSet<String>();
        var restrictions = new LinkedHashSet<String>();
        var context = new ArrayList<String>();
        boolean reference = false;
        boolean source = !input.sourceText().isBlank();
        boolean hasNegative = rule("style.negative").matcher(input.prose()).find();
        for (String sentence : input.sentences()) {
            if (MEASUREMENTS.matcher(sentence).matches()) {
                source = true;
                context.add(sentence);
                continue;
            }
            var data = SOURCE.matcher(sentence);
            if (hasNegative && rule("style.field").matcher(sentence).matches()) {
                context.add(sentence);
                continue;
            }
            if (data.matches()) {
                source |= !rule("field.empty").matcher(data.group(1)).matches();
                context.add(sentence);
                continue;
            }
            reference |= refersToSource(sentence);
            for (String part : LINK.split(sentence)) {
                String clause = part.strip().replaceFirst("^(?:[-*•]|\\d+[.)])\\s*", "").replaceFirst("[.!?。！？]+$", "");
                if (clause.isBlank()) continue;
                var style = StyleDirective.positive(clause);
                if (style != null) {
                    restrictions.add(style);
                    continue;
                }
                var negative = NEGATIVE.matcher(clause);
                if (negative.find()) {
                    String what = clause.substring(0, negative.start()).strip();
                    String suffix = negative.group();
                    boolean exclude = suffix.startsWith("빼") || suffix.startsWith("제외") || suffix.equals("없이");
                    if (what.endsWith("넣") || what.endsWith("쓰")) {
                        what = what.substring(0, what.length() - 1).strip();
                        exclude = true;
                    }
                    if (!what.isEmpty()) restrictions.add(PARTICLE.matcher(what).replaceFirst("") + (exclude ? " 제외" : " 금지"));
                    continue;
                }
                var action = VERB.matcher(clause);
                boolean explicit = action.find();
                boolean implied = !tasks.isEmpty() && LAST.matcher(clause).replaceFirst("").length() < clause.length()
                    && clause.matches(".*(?:까지|이랑|랑\\s|한\\s*번에).*");
                if (!explicit && !implied) {
                    context.add(clause);
                    continue;
                }
                String subject = SOURCE_PREFIX.matcher(explicit ? clause.substring(0, action.start()).strip() : clause).replaceFirst("");
                var preference = PREFERENCE.matcher(subject);
                if (explicit && preference.find()) {
                    restrictions.add("작성 기준: " + switch (preference.group(1)) {
                        case "깔끔하게" -> "중복 내용 통합 및 항목별 핵심 내용 구분";
                        case "트렌디하게" -> "첫 문장에 핵심 메시지 배치 및 일상어 중심의 짧은 문장 사용";
                        case "적당히" -> "핵심 내용 우선 제시 및 항목별 한 가지 요점 유지";
                        default -> "주요 항목별 근거 명시 및 요청 조건 누락 여부 확인";
                    });
                    subject = subject.substring(0, preference.start()).strip();
                }
                subject = LAST.matcher(subject).replaceFirst("").strip();
                String verb = !explicit ? "작성" : action.group("verb") != null ? action.group("verb") : action.group("extract") != null ? "추출" : "작성";
                if (reference) subject = subject.replaceFirst("^(이|그|해당|위|아래|다음|이전|첨부한?)\\s+", "");
                for (String item : subject.split("(?<=개|건|편|장)(?:이랑|랑|와|과)\\s+")) {
                    String object = PARTICLE.matcher(item.strip()).replaceFirst("");
                    if (!object.isBlank()) tasks.add(object + " " + verb);
                }
            }
        }
        return new InstructionList(List.copyOf(tasks), List.copyOf(restrictions), List.copyOf(context),
            reference && !source && context.stream().noneMatch(line -> !line.contains(":") && !line.contains("：")
                && !rule("create.cosmetic").matcher(line).find() && !rule("field.empty").matcher(line).matches()),
            input.prose().matches("(?s).*(?:주고|주시고|한\\s*번에)\\s*[,，]?\\s*.*"));
    }

    boolean constraintsOnly() {
        return tasks.isEmpty() && !restrictions.isEmpty() && context.stream().allMatch(c -> rule("create.cosmetic").matcher(c).find());
    }

    boolean refined() {
        return restrictions.stream().anyMatch(item -> item.startsWith("작성 기준: "));
    }

    boolean structured() {
        return !tasks.isEmpty() && (chained && tasks.size() > 1 || restrictions.size() > 1
            || restrictions.stream().anyMatch(StyleDirective::isStyle));
    }

    List<String> numbered() {
        return java.util.stream.IntStream.range(0, tasks.size())
            .mapToObj(i -> (i + 1) + ") " + tasks.get(i)).toList();
    }

    String sourcePrompt(String source) {
        var constraints = new ArrayList<>(constraints());
        constraints.add("원문에 근거해 요청 순서대로 결과 구분");
        String plan = new ExecutionBrief("자료 분석 및 편집 담당자", List.of(),
            String.join("\n", numbered()), constraints, "").markdown();
        return plan + "\n\n# Input Data\n" + (source.isBlank() ? "[입력 필요: 원문]" : source);
    }

    List<String> constraints() {
        var result = new LinkedHashSet<String>();
        for (String clause : context) {
            String value = isData(clause) ? clause : PromptDetails.requirement(clause);
            if (!value.isBlank()) result.add(value);
        }
        for (String restriction : restrictions) result.add(StyleDirective.isStyle(restriction) || restriction.startsWith("작성 기준: ")
            ? restriction : "필수 조건: " + restriction);
        return List.copyOf(result);
    }
}
