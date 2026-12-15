package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** A task and its supporting evidence, never an answer or a generated query. */
record ExecutionBrief(String role, List<String> context, String task, List<String> constraints, String summary) {
    private static final Pattern TOKEN = Pattern.compile("<[A-Z_]+_\\d+>|\\[REDACTED_UNKNOWN\\]");
    private static final Pattern POLICY = Pattern.compile("^(?:사내\\s*)?(?:약관|규정|정책|지침|원칙)(?:상|에\\s*따라|으로|은|는|상으로)?\\s*[:：]?\\s*(.+)$");
    private static final Pattern WRITE = Pattern.compile(
        "(?<channel>(?:(?:안내|회신|응대|답장|답변)\\s+)?[가-힣A-Za-z]+?)[을를]?\\s*(?:좀\\s*)?(?:써|작성해|보내|만들어)\\s*(?:주세요|줘요?|주실래요)$");
    private static final Pattern QUERY = Pattern.compile("(?i)(?:SQL|쿼리|조회|검색|뽑아|추출|출력)");
    private static final Pattern END = Pattern.compile("[.!?。！？]+$");

    ExecutionBrief {
        context = List.copyOf(new LinkedHashSet<>(context));
        constraints = List.copyOf(new LinkedHashSet<>(constraints));
    }

    static Optional<ExecutionBrief> extract(PromptRules.Prepared prepared) {
        String prose = prepared.prose();
        if (prose.contains("{") || prose.contains("://")) return Optional.empty();
        boolean query = prose.contains("<TABLE_") && QUERY.matcher(prose).find();
        boolean policy = prose.matches("(?s).*(?:약관|규정|정책|지침|원칙).*(?:불가|금지|가능|제한|대상|허용).*");
        if (!query && !policy) return Optional.empty();

        var facts = new ArrayList<String>();
        var constraints = new ArrayList<String>();
        String task = null;
        boolean hasPolicy = false;
        boolean rephrased = false;
        var clauses = PreflightPolicy.rule("prompt.sentences").splitAsStream(prose)
            .flatMap(line -> Pattern.compile("(?<=는데|인데|라고|지만|습니다)[,，]\\s*").splitAsStream(line)).toList();
        for (String sentence : clauses) {
            String clause = END.matcher(sentence.strip()).replaceFirst("").replaceFirst("^(?:아\\s*)?그리고\\s+", "");
            if (clause.isBlank()) continue;
            String style = StyleDirective.positive(clause);
            if (style != null && !WRITE.matcher(clause).find()) {
                constraints.add(style);
                rephrased = true;
                continue;
            }
            if (query) {
                if (clause.contains("<TABLE_") || clause.contains("<COLUMN_")) {
                    var tables = tokens(clause, "TABLE");
                    var columns = tokens(clause, "COLUMN");
                    if (!tables.isEmpty()) facts.add("테이블: " + String.join(", ", tables));
                    if (!columns.isEmpty()) facts.add("컬럼: " + String.join(", ", columns));
                    continue;
                }
                var exclusion = Pattern.compile("^(.+?)[은는을를]?\\s*(?:빼고|제외하고|제외해|빼\\s*줘|제외$)").matcher(clause);
                if (exclusion.find()) {
                    constraints.add("조회 대상에서 " + exclusion.group(1).strip() + " 제외");
                    continue;
                }
                String criterion = clause.replaceFirst("\\s*(?:리스트|목록|명단|내역)?[을를]?\\s*(?:좀\\s*)?(?:뽑아|조회해|찾아|추출해|출력해|작성해)\\s*(?:줘요?|주세요)$", "")
                    .replaceFirst("\\s*(?:리스트|목록|명단)[을를]?$", "")
                    .replaceAll("중에\\s+", "중 ").replaceAll("한\\s*번이라도\\s*한", "1회 이상 수행한")
                    .replaceFirst("사람들$", "대상자");
                if (!criterion.isBlank()) facts.add("조회 조건: " + PromptDetails.requirement(criterion));
                continue;
            }
            var policyMatch = POLICY.matcher(clause);
            if (policyMatch.matches()) {
                hasPolicy = true;
                facts.add("적용 기준: " + PromptDetails.requirement(policyMatch.group(1).replaceFirst("(?:잖아요|거든요|인데|이야)$", "")));
                continue;
            }
            var write = WRITE.matcher(clause);
            if (write.find()) {
                if (style != null) {
                    constraints.add(style);
                    rephrased = true;
                }
                String channel = write.group("channel").replaceFirst("[을를]$", "");
                String proposal = clause.substring(0, write.start()).strip()
                    .replaceFirst("^(?:기분\\s*나쁘지\\s*않게|불쾌하지\\s*않게)\\s*(?:잘\\s*)?(?:달래서|설명해서)?\\s*", "")
                    .replaceFirst("(?:마무리하는|안내하는|전달하는)\\s*$", "")
                    .replaceFirst("(?:걸로|것으로)\\s*$", "").strip()
                    .replaceFirst("(?:주는|드리는|제공하는|지급하는)$", " 지급")
                    .replaceFirst("짜리\\s+", " ").replaceAll("\\s+", " ").strip();
                if (!proposal.isBlank()) facts.add("제안: " + PromptDetails.requirement(proposal));
                task = "문의에 공감하고 적용 기준과 안내 가능한 조치를 설명하는 " + channel + " 작성";
                continue;
            }
            String issue = clause.replaceFirst("^(?:<NAME_\\d+>\\s*)?(?:회원|고객|신청자|예약자|지원자)님?\\([^)]*\\)[이가은는]?\\s*", "")
                .replaceFirst("(.+?)\\s*(?:늦었다고|지연됐다고)\\s*", "$1 지연으로 ")
                .replaceFirst("([가-힣]+)해\\s*달라고\\s*(?:난리인데|하시는데|요청하셨는데|했는데|합니다|해요)?$", "$1 요청");
            var identity = TOKEN.matcher(clause.substring(0, clause.indexOf(')') + 1)).results()
                .map(m -> m.group()).distinct().toList();
            if (!identity.isEmpty() && !issue.contains(identity.getFirst())) facts.add("문의자 정보: " + String.join(" · ", identity));
            if (!issue.isBlank()) facts.add("문의 내용: " + PromptDetails.requirement(issue));
        }
        String styleSummary = rephrased ? " · 부정 표현을 실행 기준으로 전환" : "";
        ExecutionBrief brief;
        if (query) {
            if (facts.stream().noneMatch(line -> line.startsWith("조회 조건:"))) return Optional.empty();
            if (tokens(prose, "TABLE").size() > 1 && !prose.matches("(?s).*(?:조인\\s*키|연결\\s*키|참조\\s*키).*"))
                constraints.add("[입력 필요: 테이블 간 연결 키]");
            if (prose.matches("(?s).*(?:어제|지난|전일|이번|최근|오늘|부터|까지).*") && !prose.matches("(?s).*(?:시간|시각|일자|날짜|일시)\\s*(?:기준|컬럼|필드).*"))
                constraints.add("[입력 필요: 기간 필터에 사용할 날짜 컬럼]");
            if (constraints.stream().anyMatch(c -> c.startsWith("[입력 필요:")))
                constraints.add("누락된 스키마 확인 후 작성");
            brief = new ExecutionBrief("데이터 엔지니어", facts, "조회 조건에 맞는 SQL 쿼리 작성", constraints,
                "SQL 작성 · 조회 조건과 스키마, 필터 구분" + styleSummary);
        } else {
            if (task == null || !hasPolicy) return Optional.empty();
            if (TOKEN.matcher(prose).find()) constraints.add("문의자 식별 정보는 내부 참조용으로만 사용");
            constraints.add("구성: 불편에 대한 공감 → 적용 기준 안내" +
                (facts.stream().anyMatch(line -> line.startsWith("제안:")) ? " → 대안 제시" : ""));
            brief = new ExecutionBrief("고객 응대 담당자", facts, task, constraints,
                "고객 응대 문안 작성 · 문의, 정책, 제안 구분" + styleSummary);
        }
        String output = brief.markdown();
        if (TOKEN.matcher(prose).results().anyMatch(m -> !output.contains(m.group()))
            || output.lines().anyMatch(NounPhraseNormalizer::unresolved)) return Optional.empty();
        return Optional.of(brief);
    }

    private static List<String> tokens(String input, String kind) {
        return TOKEN.matcher(input).results().map(m -> m.group()).filter(token -> token.startsWith("<" + kind + "_")).distinct().toList();
    }

    String markdown() {
        return "# Role\n" + role + (context.isEmpty() ? "" : "\n\n# Context\n- " + String.join("\n- ", context))
            + "\n\n# Task\n" + task
            + (constraints.isEmpty() ? "" : "\n\n# Constraints\n- " + String.join("\n- ", constraints));
    }
}
