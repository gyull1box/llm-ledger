package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.example.llmledger.domain.preflight.CompilerRequest.Question;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;

import static com.example.llmledger.domain.preflight.FeedbackType.*;
import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

/** Local fallback only. Valid Gemini plans bypass request parsing and rendering. */
public final class PromptCompiler {
    public static final Feedback CLARIFY = new Feedback(COMPILER_MODE, "MODE_1");
    private static final Feedback ENRICH = new Feedback(COMPILER_MODE, "MODE_2");
    private static final Feedback COMPRESS = new Feedback(COMPILER_MODE, "MODE_3");
    private static final Pattern EXCLUSION = Pattern.compile(
        "^(.+?)[을를은는]?\\s*(?:사용하|쓰|넣|포함하|첨부하|언급하|공개하)?지\\s*(?:말고|마라|마|마세요|말아\\s*(?:줘요?|주세요))$");

    private PromptCompiler() {}

    public static boolean preservesProtectedData(String masked, String result) {
        return Pattern.compile("\\[(?:PII|REDACTED)_[A-Z0-9_]+]").matcher(masked).results()
            .allMatch(m -> result.contains(m.group()))
            && CodeBlockPreservingOptimizer.extract(masked).blocks().stream().allMatch(result::contains);
    }

    public static List<PromptRules.Result> candidates(PromptRules.ProtectedPrompt input, int budget) {
        var request = CompilerRequest.parse(CompilerInput.isolate(input));
        return switch (request.decide()) {
            case CompilerRequest.Clarify missing -> List.of(pending(input, budget, missing.questions()));
            case CompilerRequest.Ready ignored -> new Plan(request).render(input, budget);
        };
    }

    private static PromptRules.Result pending(PromptRules.ProtectedPrompt input, int budget, List<Question> questions) {
        var notes = new ArrayList<Feedback>();
        notes.add(CLARIFY);
        boolean scope = questions.stream().anyMatch(q -> q.guide().startsWith("범위:"));
        notes.add(new Feedback(BROAD_REQUEST, scope
            ? "요청 범위가 넓습니다. 사용 환경과 필요한 동작을 구체적으로 알려 주시면 불필요한 출력을 줄이고 원하는 결과에 더 가까워집니다."
            : "정보 보완 필요 · 실행 보류 및 예상 비용 유지"));
        questions.stream().distinct().limit(2).forEach(item -> {
            notes.add(new Feedback(CLARIFICATION_QUESTION, item.question()));
            notes.add(new Feedback(GUIDE_EXAMPLE, item.guide()));
        });
        return new PromptRules.Result(input.protectedText(), budget, new Quality(75, 75), notes);
    }

    private static final class Plan {
        private final CompilerRequest request;
        private final Set<String> tasks = new LinkedHashSet<>();
        private final Set<String> facts = new LinkedHashSet<>();
        private final Set<String> limits = new LinkedHashSet<>();
        private final List<Feedback> notes = new ArrayList<>();
        private final boolean explicitLength;
        private boolean shortened;
        private boolean pruned;
        private boolean reducedExplanation;
        private boolean positive;
        private boolean clarified;
        private boolean duplicate;
        private String role;

        Plan(CompilerRequest request) {
            this.request = request;
            explicitLength = rule("compiler.limit").matcher(request.input().instructions()).find();
        }

        private String clean(String raw) {
            String value = CompilerPhrasing.clean(raw);
            pruned |= !value.equals(raw.strip().replaceAll("\\s+", " "));
            return value;
        }

        private String preferences(String clause) {
            var terms = rule("compiler.preference").matcher(clause);
            String subject = terms.replaceAll(hit -> {
                clarified = true;
                String direction = switch (hit.group()) {
                    case "깔끔하게" -> "중복 내용 통합 및 항목별 핵심 내용 구분";
                    case "트렌디하게" -> "첫 문장에 핵심 메시지 배치 및 짧은 일상어 사용";
                    case "잘" -> "항목별 근거 제시 및 요청 조건 누락 여부 확인";
                    case "적당히" -> "핵심 내용 우선 제시 및 항목별 한 가지 요점 유지";
                    default -> explicitLength ? "서론 생략 및 핵심 내용 우선 제시" : "서론 생략 및 핵심 5항목 이내 요약";
                };
                shortened = true;
                duplicate |= !limits.add(direction);
                return "";
            });
            subject = rule("compiler.format").matcher(subject).replaceAll(hit -> {
                duplicate |= !limits.add("출력 형식: " + hit.group(1));
                return "";
            });
            subject = rule("compiler.limit").matcher(subject).replaceAll(hit -> {
                duplicate |= !limits.add("분량: " + hit.group().replaceFirst("(?:으?로만?)$", ""));
                return "";
            });
            subject = CompilerRequest.TONE.matcher(subject).replaceAll(hit -> {
                String tone = hit.group();
                String direction = StyleDirective.positive(tone);
                if (direction == null && tone.endsWith("않게")) return tone;
                positive |= direction != null;
                duplicate |= !limits.add(direction != null ? direction
                    : "어조: " + tone.replaceFirst("(?:으?로만?)$", "") + " 표현");
                return "";
            });
            return subject.replaceAll("\\s+", " ").strip();
        }

        private void limit(String clause) {
            if (clause.matches("(?:너무\\s*)?(?:길게|장황하게)\\s*(?:쓰|작성하|만들)지\\s*(?:마|말).*")) {
                positive = true;
                shortened = true;
                limits.add(explicitLength ? "서론 생략 및 핵심 내용 우선 제시" : "서론 생략 및 핵심 5항목 이내 요약");
                return;
            }
            var choice = InstructionBrief.CHOICE.matcher(clause);
            if (choice.find()) {
                limits.addAll(InstructionBrief.choiceLimits(clause.substring(0, choice.start())));
                return;
            }
            var report = rule("evidence.report").matcher(clause);
            if (report.matches() && clause.matches(".*(?:큰일\\s*났|급해|걱정).*") && !clause.matches(".*[\\d<\\[].*")) {
                limits.add(report.group(1) + " " + report.group(2) + "용 요약 포함");
                pruned = true;
                return;
            }
            String value = preferences(clean(clause));
            if (value.matches("\\S+별로\\s*부탁(?:해요?|드립니다|드려요)")) {
                limits.add(value.split("별로")[0] + "별 구분");
                return;
            }
            if (value.isBlank() || value.matches("^(?:너무\\s*)?(?:부탁(?:해요?|드려요|드립니다)|해\\s*(?:줘|주세요)|해요|정리|작성)$")) return;
            String direction = StyleDirective.positive(value);
            if (direction != null) {
                positive = true;
                duplicate |= !limits.add(direction);
                return;
            }
            var exclusion = EXCLUSION.matcher(value);
            if (exclusion.matches()) {
                positive = true;
                duplicate |= !limits.add(exclusion.group(1).strip() + " 제외");
                return;
            }
            String nominal = CompilerPhrasing.fact(value);
            reducedExplanation |= CompilerPhrasing.reducedExplanation(value, nominal);
            if (!nominal.isBlank()) duplicate |= !limits.add(nominal);
        }

        private boolean enrich() {
            String task = tasks.iterator().next();
            String verb = request.actions().getFirst().verb();
            String source = request.input().instructions();
            boolean compare = verb.equals("비교") || task.matches(".*(?:장단점|차이|비교| vs ).*");
            boolean writing = verb.matches("작성|기획|생성|제작|구성|제안");
            boolean open = compare || writing || verb.matches("설명|추천|설계|정리|요약");
            boolean hasFormat = limits.stream().anyMatch(s -> s.startsWith("출력 형식:"));
            boolean extensive = source.matches("(?s).*(?:상세|자세|장문|전체|빠짐없이|모두|전부|\\d+\\s*(?:개|건|가지|쪽|장|항목)).*");
            if (role == null) {
                if (compare) role = "대안 비교 및 평가 담당자";
                else if (writing) role = "문안 작성 담당자";
                else role = switch (verb) {
                    case "설명" -> "개념 설명 전문가";
                    case "분석", "진단", "복구" -> "문제 분석 담당자";
                    default -> verb + " 담당자";
                };
            }
            if (open && !request.input().code() && tasks.size() == 1) {
                if (!source.matches("(?s).*(?:서론|결론|도입부|맺음말).*(?:포함|추가|넣|작성).*")) {
                    limits.remove("서론 생략 및 핵심 내용 우선 제시");
                    if (limits.remove("서론 생략 및 핵심 5항목 이내 요약")) limits.add("핵심 5항목 이내 요약");
                    limits.add("서론·결론 생략");
                }
                if (!hasFormat) {
                    if (compare) limits.add("출력 형식: 비교 기준별 마크다운 표");
                    else if (writing && task.matches("(?i).*(?:메일|서신|편지|e-mail|email)\\s+\\S+$"))
                        limits.add("출력 형식: 제목과 본문 구분, 본문 핵심 내용은 불릿으로 구성");
                    else limits.add("출력 형식: 핵심 내용 중심의 불릿 목록");
                }
                if (!explicitLength && !extensive) {
                    limits.add("항목별 한 문장 이내 요약");
                    if (writing) limits.add("분량: 300자 이내");
                }
                if (writing) limits.add("입력에 없는 수치와 고유명사 제외");
            } else if (limits.isEmpty()) {
                limits.add("요청 범위와 제공된 자료에 근거한 결과 제시");
            }
            notes.add(new Feedback(CONTEXT_REORDERED, "주제와 결과물 유지 · 역할과 출력 기준 보강"));
            return open && !writing && !explicitLength && !extensive && !hasFormat
                && tasks.size() == 1 && !request.input().code() && !shortened;
        }

        List<PromptRules.Result> render(PromptRules.ProtectedPrompt input, int budget) {
            request.limits().forEach(this::limit);
            for (String raw : request.background()) {
                String value = clean(raw);
                if (value.isBlank()) continue;
                if (value.startsWith("역할: ")) {
                    role = CompilerPhrasing.fact(value.substring(4));
                    continue;
                }
                var event = RepeatedOperation.extract(value);
                if (event.isPresent() && !value.matches(".*[\\d<\\[].*")) {
                    var issue = event.get();
                    var stack = PromptDetails.STACK.matcher(value).results().map(java.util.regex.MatchResult::group)
                        .distinct().collect(java.util.stream.Collectors.joining(", "));
                    String environment = issue.context();
                    for (String tech : stack.split(", ")) {
                        if (!environment.contains(tech)) environment = environment.isBlank() ? tech : environment + ", " + tech;
                    }
                    if (!environment.isBlank()) facts.add("기술 환경: " + environment);
                    facts.addAll(issue.conditions());
                    continue;
                }
                String nominal = CompilerPhrasing.fact(value);
                reducedExplanation |= CompilerPhrasing.reducedExplanation(value, nominal);
                if (!nominal.isBlank()) duplicate |= !facts.add(nominal);
            }
            for (var action : request.actions()) {
                String target = preferences(clean(action.target()));
                var include = InstructionBrief.INCLUDE.matcher(target);
                if (include.matches()) {
                    limits.add("필수 포함: " + CompilerPhrasing.fact(include.group(1)
                        .replaceFirst("수 있다는 (?:점|사실)$", "수 있음")
                        .replaceFirst("수 없다는 (?:점|사실)$", "수 없음")));
                    target = include.group(2);
                }
                var choice = rule("detail.direct-comparison").matcher(target);
                if (!choice.lookingAt()) choice = rule("detail.joined-comparison").matcher(target);
                if (choice.lookingAt()) {
                    String rest = target.substring(choice.end());
                    String extra = rest.replaceFirst("^(?:에서\\s*\\S+야\\s*할지|[을를]?\\s*비교하고)\\s*", "");
                    if (!rest.equals(extra) && !extra.isBlank()) {
                        tasks.add(choice.group("first") + " vs " + choice.group("second") + " 비교");
                        target = extra.replaceFirst("원인(?:이랑|과)\\s*", "원인 분석 및 ");
                    }
                }
                if (request.input().log()) target = target.replaceFirst("^(?:아래|위|다음|이)?\\s*로그에서\\s+", "");
                if (target.isBlank() && !tasks.isEmpty() && action.verb().matches("작성|정리|제시|출력")) continue;
                for (String part : target.split("(?<=개|건|편|장)(?:이랑|랑|와|과)\\s+")) {
                    String task = CompilerPhrasing.task(action, part, !request.input().data().isEmpty());
                    duplicate |= !tasks.add(task);
                }
            }
            facts.removeAll(tasks);
            facts.removeAll(limits);
            limits.removeAll(tasks);
            var evidenceBlocks = request.input().outputData();
            boolean repeatedLogs = !evidenceBlocks.equals(request.input().data());
            boolean compress = pruned || duplicate || reducedExplanation || repeatedLogs;
            notes.addFirst(compress ? COMPRESS : ENRICH);
            boolean compareCaps = !compress && !tasks.isEmpty() && enrich();
            if (tasks.isEmpty() || Stream.of(tasks, facts, limits).flatMap(Set::stream).anyMatch(CompilerPhrasing::incomplete)
                    || role != null && CompilerPhrasing.incomplete(role)) {
                return List.of(pending(input, budget, List.of(new Question(
                    "수행할 작업과 반드시 지켜야 할 조건을 구분해 주시겠어요?", "요청: [대상 및 수행할 작업]"))));
            }
            var sections = new ArrayList<String>();
            if (role != null) sections.add("# Role\n" + role);
            if (!facts.isEmpty()) sections.add("# Context\n- " + String.join("\n- ", facts));
            sections.add("# Task\n" + (tasks.size() == 1 ? tasks.iterator().next() : "- " + String.join("\n- ", tasks)));
            String main = String.join("\n\n", sections);
            if (repeatedLogs)
                notes.add(new Feedback(REDUNDANCY_DETECTED, "동일한 정보 로그를 반복 횟수로 압축"));
            String evidence = evidenceBlocks.isEmpty() ? "" : "\n\n# Input Data\n" + String.join("\n", evidenceBlocks);
            String constraints = limits.isEmpty() ? "" : "# Constraints\n- " + String.join("\n- ", limits);
            if (!compress && request.actions().getFirst().verb().matches("조회|안내|검색|계산")) {
                sections.add(sections.size() - 1, constraints);
                main = String.join("\n\n", sections);
                constraints = "";
            }
            String base = main + (constraints.isEmpty() ? "" : "\n\n" + constraints);
            String prompt = base + evidence;
            if (rule("prompt.protected-token").matcher(input.protectedText()).results().anyMatch(m -> !prompt.contains(m.group()))) {
                return List.of(pending(input, budget, List.of(new Question("작업에 필요한 자료와 조건을 각각 입력해 주시겠어요?",
                    "원문: [마스킹한 입력 자료]"))));
            }
            if (pruned) notes.add(new Feedback(BOILERPLATE_REMOVED, "인사말과 구어체 표현 정리"));
            if (reducedExplanation) notes.add(new Feedback(CONTEXT_REORDERED, "구어체 설명의 명사형 압축"));
            if (duplicate) notes.add(new Feedback(REDUNDANCY_DETECTED, "중복 지시 통합"));
            if (positive) notes.add(new Feedback(STYLE_CONSTRAINT, "부정 제약을 실행 기준으로 정리"));
            if (clarified) notes.add(new Feedback(STYLE_CONSTRAINT, "모호한 표현을 구체적인 작성 기준으로 변환"));
            if (!request.input().data().isEmpty()) notes.add(new Feedback(CONTEXT_REORDERED, "지시와 입력 자료 분리"));
            int cap = Math.min(budget, !compareCaps && (shortened || !limits.isEmpty()) && !explicitLength && !request.input().code()
                ? 300 : Math.max(300, budget / 2));
            var compact = result(prompt, budget, cap);
            if (compress && (pruned || duplicate) && tasks.size() == 1 && facts.isEmpty() && role == null
                    && !limits.isEmpty() && limits.size() <= 3 && evidence.isEmpty()) {
                String brief = main + "\n- " + String.join(" · ", limits);
                return List.of(compact, result(brief, budget, cap));
            }
            if (!compareCaps || cap <= 300) return List.of(compact);
            String concise = base + "\n- 핵심 항목 다섯 개 이내로 제한" + evidence;
            return List.of(compact, result(concise, budget, 300));
        }

        private PromptRules.Result result(String prompt, int budget, int cap) {
            var changes = new ArrayList<>(notes);
            changes.add(new Feedback(CONTEXT_REORDERED, "작업과 조건의 명사형 구조화"
                + (cap < budget ? " · 출력 상한 " + budget + " → " + cap + "토큰" : "")));
            return new PromptRules.Result(prompt, cap, new Quality(85, 100), changes);
        }
    }
}
