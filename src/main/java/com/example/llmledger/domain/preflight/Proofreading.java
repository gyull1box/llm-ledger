package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** Keep the editing brief separate from the text to be edited. Never generate the requested document. */
final class Proofreading {
    private Proofreading() {}

    static boolean requested(String text) {
        return (rule("review.spelling").matcher(text).find() || rule("review.gaps").matcher(text).find())
                && rule("review.examine").matcher(text).find()
            || rule("review.document").matcher(text).find() && rule("review.revise").matcher(text).find();
    }

    static Optional<PromptRules.Result> review(PromptRules.Prepared prepared, int budget) {
        String brief = prepared.prose();
        String source = "";
        var label = rule("review.source").matcher(brief);
        if (label.find()) {
            source = brief.substring(label.end()).strip();
            brief = brief.substring(0, label.start()).strip();
            if (brief.isBlank()) {
                int split = source.lastIndexOf('\n');
                if (split < 0 || !requested(source.substring(split + 1))) return Optional.empty();
                brief = source.substring(split + 1).strip();
                source = source.substring(0, split).strip();
            }
        }
        if (!requested(brief) || RequestClarity.inconsistent(prepared.sentences())) return Optional.empty();
        if (rule("field.empty").matcher(source).matches()) source = "";
        var document = rule("review.document").matcher(brief);
        boolean career = document.find();
        var focus = new LinkedHashSet<String>();
        rule("review.spelling").matcher(brief).results().map(MatchResult::group).forEach(focus::add);
        if (rule("review.gaps").matcher(brief).find()) focus.add("내용 누락");
        var context = new ArrayList<String>();
        var conditions = new ArrayList<String>();
        String target = career ? document.group().replace("자소서", "자기소개서") : "원문";
        if (career) {
            var role = rule("review.position").matcher(brief);
            var level = rule("review.level").matcher(brief);
            String position = role.find() ? role.group().replaceFirst("^(?:(?:나|저|이번에|경력직|신입|지원|우리)\\s+)+", "") : "";
            if (!position.isBlank()) context.add("지원 직무: " + position);
            if (level.find()) context.add("경력 구분: " + level.group());
            var skills = new LinkedHashSet<String>();
            for (String key : List.of("detail.stack", "review.focus")) {
                rule(key).matcher(brief).results().map(MatchResult::group)
                    .filter(s -> !s.matches(".*(?:위주|중심|이랑|으로|경험|성과|는데|한데|하게|고|적인|어떤|좀|이런|되게|더욱)$")).forEach(skills::add);
            }
            if (!skills.isEmpty()) context.add("강조할 경험: " + String.join(", ", skills));
            conditions.add("초안에서 확인되는 사실만 사용하고 수치가 없으면 정성적 결과로 설명");
            conditions.add("구성: 문제 상황 → 본인의 판단과 실행 → 검증 가능한 성과");
        }
        if (source.isBlank()) {
            var quoted = Pattern.compile("[\"“]([^\"”\\n]+)[\"”]").matcher(brief);
            if (!career && quoted.find()) source = quoted.group(1);
        }
        if (source.isBlank() && (!career || context.isEmpty())) {
            // Unlabelled paragraphs may themselves contain the source. Preserve them for ordinary analysis.
            if (!career && brief.lines().count() > 1) return Optional.empty();
            return Optional.of(new PromptRules.Result(prepared.input().protectedText(), budget, new Quality(75, 75), List.of(
                new Feedback(FeedbackType.BROAD_REQUEST, "검토할 원문이 필요합니다. 자료를 넣기 전까지 최적화와 비용 절감을 보류합니다."),
                new Feedback(FeedbackType.MISSING_CONSTRAINTS, "검토 항목: " + (focus.isEmpty() ? target + " 첨삭" : String.join(", ", focus))),
                new Feedback(FeedbackType.GUIDE_EXAMPLE, "원문: [입력 필요: 검토할 원문]"))));
        }
        if (!focus.isEmpty()) context.add("검토 항목: " + String.join(", ", focus));
        if (brief.matches("(?s).*(?:표로|표\\s*형식).*")) conditions.add("표 형식으로 제시");
        var limit = Pattern.compile("\\d+\\s*(?:자|줄|개|가지|항목|문장)(?:\\s*(?:이내|이상|이하|미만))?").matcher(brief);
        while (limit.find()) conditions.add("분량: " + limit.group());
        conditions.add(career ? "출력: 수정한 본문과 주요 변경 이유 제시" : "출력: 위치별 문제점, 수정안, 확인할 정보 제시");
        if (source.isBlank()) conditions.add("초안 확보 후 첨삭 진행");
        String kind = career ? "채용/이력서 첨삭" : "문서 교정";
        var plan = new ExecutionBrief(career ? "채용 평가자 관점의 경력 문서 편집자" : "문서 교정 담당자", context,
            career ? target + "에서 직무 역량과 기여가 드러나도록 문장 수정" : "검토 항목별 원문 점검과 수정 방향 제시",
            conditions, kind + " · 검토 기준과 입력 자료 분리");
        String output = plan.markdown() + "\n\n# Input Draft\n" + (source.isBlank() ? "[입력 필요: " + target + " 초안]" : source);
        if (rule("prompt.protected-token").matcher(brief).results().anyMatch(token -> !output.contains(token.group())))
            return Optional.empty();
        var notes = new ArrayList<>(prepared.feedback());
        notes.add(new Feedback(FeedbackType.CONTEXT_REORDERED, plan.summary()));
        return Optional.of(new PromptRules.Result(output, Math.min(budget, Math.max(300, budget / 2)), new Quality(85, 100), notes));
    }
}
