package com.example.llmledger.domain.preflight;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Assemble the audit from the requested document, evidence and outline. */
final class ReadmeAuditRules {
    private static final Pattern FILE = Pattern.compile("(?i)(?<![\\w./-])(?:[\\w./-]+\\.(?:md|rst|adoc)|README)\\b");
    private static final Pattern REVISION = Pattern.compile("작성|수정|갱신|개정|보완|rewrite|update", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUDIT = Pattern.compile("검증|확인|검토|대조|팩트체크|audit", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECTIONS = Pattern.compile("(?:섹션|목차|항목)\\s*\\((?<items>[^)]+)\\)");
    private static final Pattern TOOL = Pattern.compile("(?i)\\b(?:gradlew?|pytest|npm|yarn|mvnw?|cargo|go|pnpm|make)\\b|[A-Z]+\\s+/\\S+");

    private ReadmeAuditRules() {}

    static boolean matches(String text) {
        return FILE.matcher(text).find() && REVISION.matcher(text).find() && AUDIT.matcher(text).find();
    }

    static PromptRules.Result optimize(String input, int maxTokens) {
        var file = FILE.matcher(input);
        if (!file.find()) throw new IllegalArgumentException("Missing document");
        String name = file.group();
        if (name.equalsIgnoreCase("README")) name += ".md";
        var outline = SECTIONS.matcher(input);
        var scope = new ArrayList<String>();
        if (outline.find()) scope.add("목차: " + outline.group("items").replaceAll("\\s+", " ").strip());
        for (String clause : SECTIONS.matcher(input).replaceFirst("").split("(?<=[.!?])\\s+|\\R")) {
            String cleaned = PromptDetails.requirement(clause.strip().replaceFirst("다음\\s+을\\s+순서대로.*", ""))
                .replaceFirst("(?:한다|하세요)$", "");
            if (!cleaned.isBlank()) scope.add(cleaned);
        }
        boolean local = input.matches("(?s).*(?:로컬|실제 API|실측|서버 실행).*");
        var lines = new ArrayList<String>();
        lines.add("### 1단계. " + (local ? "로컬 실측과 팩트체크" : "검증 근거 확인"));
        lines.add("- 요청한 근거와 문서 대조, 확인할 수 없는 항목 구분");
        if (local && name.equalsIgnoreCase("README.md") && !TOOL.matcher(input).find()
                && input.contains("테스트") && input.contains("API") && !input.matches("(?s).*(?:금지|제외|하지\\s*마).*")) {
            for (String key : List.of("test", "endpoint")) {
                String example = PreflightPolicy.reference(key);
                if (example != null) lines.add("- 이 저장소에 해당할 때만 참고할 예시: " + example);
            }
        }
        lines.add("\n### 2단계. 사용자 관점에서 " + name + " 재작성");
        scope.stream().distinct().forEach(item -> lines.add("- " + item));
        lines.add("\n### 3단계. 최종 보고");
        lines.add("- 수정 내역과 실제 확인 결과, 미검증 항목 구분");
        return new PromptRules.Result(String.join("\n", lines), maxTokens, new Quality(75, 100),
            List.of(new Feedback(FeedbackType.CONTEXT_REORDERED, "문서와 검증 근거, 재작성 조건, 보고 순서 구분")));
    }
}
