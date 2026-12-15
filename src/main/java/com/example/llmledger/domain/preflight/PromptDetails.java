package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class PromptDetails {

    static final Pattern STACK = rule("detail.stack");

    private static final Pattern DIRECT_COMPARISON = rule("detail.direct-comparison");
    private static final Pattern JOINED_COMPARISON = rule("detail.joined-comparison");
    private static final Pattern APPROACH_COMPARISON = rule("detail.approach-comparison");
    private static final Pattern COMPARISON_USE = rule("detail.comparison-use");
    private static final Pattern COMPARISON_CRITERIA = rule("detail.comparison-criteria");
    private static final Pattern ARCHITECTURE_REQUEST = rule("detail.architecture-request");
    private static final Pattern DESIGN_WITH_DELIVERABLE = rule("detail.design-with-deliverable");
    private static final Pattern AUTHORING_ENDING = rule("detail.authoring-ending");
    private static final Pattern REQUIRED_ENDING = rule("detail.required-ending");
    private static final Pattern INCLUDE_ENDING = rule("detail.include-ending");
    private static final String ARCHITECTURE_PURPOSE = text("detail.architecture-purpose");
    static final String ARCHITECTURE_FORMAT = "구성: 아키텍처 설계 근거 → 컴포넌트와 처리 흐름 → 구현 코드";
    private static final Pattern REQUIRED = rule("detail.required");
    private static final Pattern CONDITION = rule("detail.condition");
    private static final Pattern SYMPTOM = rule("detail.symptom");
    private static final Pattern DEBUG_REQUEST = rule("detail.debug-request");
    private static final Pattern CONNECTOR = rule("detail.connector");
    private static final Pattern REQUEST_ENDING = rule("detail.request-ending");
    private static final Pattern OUTPUT_DIRECTIVE = rule("detail.output-directive");
    private static final Pattern WORRY_ENDING = rule("detail.worry-ending");
    private static final Pattern ACTION_PARTICLE = rule("detail.action-particle");
    private static final Pattern CLAUSES = rule("detail.clauses");
    private static final Pattern PURPOSE_TAIL = rule("detail.purpose-tail");
    private static final Pattern SLOT_LABEL = rule("detail.slot-label");
    private static final Pattern INCORRECT_SAVINGS = rule("detail.incorrect-savings");
    private static final Pattern REQUESTED_FIELDS = rule("detail.requested-fields");
    private static final Pattern DEFER_OPTIMIZATION = rule("detail.defer-optimization");
    private static final Pattern AUXILIARY_REQUEST = rule("detail.auxiliary-request");
    private static final Pattern STATUS_ERROR = rule("detail.status-error");
    private static final Pattern DEBUG_STEPS = rule("detail.debug-steps");
    private static final Pattern REPEATED_ERROR = rule("detail.repeated-error");
    static final Pattern DISCONNECTED_CLIENT = rule("detail.disconnected-client");
    private static final Pattern EXCEPTION = Pattern.compile("(?<![\\w$])(?:NPE|[A-Za-z_$][\\w$]*(?:Error|Exception))(?![\\w$])");
    private static final Pattern TRIGGER = Pattern.compile("^(.{1,80}?(?:할 때|을 때|될 때|하면|되면|\\s시))\\s+");
    private static final Pattern REDIS_CLIENT = rule("detail.redis-client");
    private static final Pattern JAVA_FENCE = rule("detail.java-fence");
    private PromptDetails() {}

    static boolean misreportedCost(String text) {
        return INCORRECT_SAVINGS.matcher(text).find();
    }

    static boolean hasTechnicalDetails(String text) {
        return STACK.matcher(text).find() || hasNamedComparison(text);
    }

    static boolean hasNamedComparison(String text) {
        return comparisonPatterns().anyMatch(pattern -> pattern.matcher(text).find())
            || text.lines().anyMatch(line -> ComparisonQuestion.parse(line).isPresent());
    }

    private static Stream<Pattern> comparisonPatterns() {
        return Stream.of(DIRECT_COMPARISON, JOINED_COMPARISON, APPROACH_COMPARISON);
    }

    static boolean requestsArchitecture(String text) {
        return ARCHITECTURE_REQUEST.matcher(text).find();
    }

    static Details extract(String text, List<String> goals, List<String> sentences, String intentTitle,
                           boolean architectureRequest, List<String> codeBlocks) {
        var notice = text("intent.draft").equals(intentTitle) && codeBlocks.isEmpty()
            ? ServiceInterruptionNotice.extract(sentences) : null;
        var constraints = new ArrayList<String>();
        var represented = new ArrayList<String>();
        if (notice != null) {
            constraints.addAll(notice.constraints());
            represented.addAll(notice.represented());
        }
        // Resolve choice and criteria clauses before interpreting conditional endings as symptoms.
        ComparisonQuestion decision = null;
        if (text("intent.decision").equals(intentTitle)) {
            for (String sentence : sentences) {
                var choice = ComparisonQuestion.parse(sentence);
                if (choice.isPresent()) {
                    decision = choice.get();
                    constraints.add("비교 검토 대상: " + decision.alternatives());
                    if (!decision.inlineCriteria().isEmpty()) {
                        constraints.add("비교 기준: " + decision.inlineCriteria());
                    }
                    represented.add(sentence);
                }
            }
            if (decision != null) {
                for (String sentence : sentences) {
                    if (represented.contains(sentence)) {
                        continue;
                    }
                    ComparisonQuestion.criteria(cleanClause(sentence)).ifPresent(criteria -> {
                        constraints.add("비교 기준: " + criteria);
                        represented.add(sentence);
                    });
                }
            }
        }
        String remaining = decision == null ? text : String.join("\n", sentences.stream()
            .filter(sentence -> !represented.contains(sentence)).toList());
        var stack = new LinkedHashSet<>(STACK.matcher(remaining).results().map(MatchResult::group).toList());
        if (codeBlocks.stream().anyMatch(block -> REDIS_CLIENT.matcher(block).find())) {
            stack.add("Redis");
        }
        if (codeBlocks.stream().anyMatch(block -> JAVA_FENCE.matcher(block).find())
                && stack.stream().noneMatch(technology -> technology.matches("(?i)Java(?: \\d+)?"))) {
            stack.add("Java");
        }
        if (!stack.isEmpty()) {
            constraints.add("기술 환경: " + String.join(", ", stack));
        }

        var comparisons = comparisonPatterns()
            .flatMap(pattern -> pattern.matcher(remaining).results())
            .map(match -> match.group("first") + " vs " + match.group("second").strip()).distinct().toList();
        var operation = architectureRequest ? java.util.Optional.<RepeatedOperation>empty()
            : sentences.stream().map(RepeatedOperation::extract).flatMap(java.util.Optional::stream).findFirst();
        String alternatives = operation.isPresent() && !comparisons.isEmpty() && rule("repeat.code").matcher(text).find()
            ? String.join(", ", comparisons) : "";
        boolean compareWithCode = !alternatives.isEmpty();
        var architecture = architectureRequest ? architecture(sentences) : null;
        if (architecture != null) {
            constraints.add("필수 포함 내용: " + architecture.requirement());
            if (architecture.source().matches(".*(?:상세히|자세히|상세하게).*")) {
                constraints.add("설명 수준: 상세히 기술");
            }
            represented.add(architecture.source());
        }
        String incidentPurpose = null;
        var conditions = new LinkedHashSet<String>();
        boolean costIssue = misreportedCost(text);
        var errors = EXCEPTION.matcher(text).results().map(MatchResult::group).distinct().toList();
        String error = !codeBlocks.isEmpty() && !architectureRequest && errors.size() == 1 ? errors.getFirst() : "";
        var statusError = STATUS_ERROR.matcher(text);
        String failure = statusError.find() ? statusError.group() : "";
        for (String sentence : sentences) {
            if (represented.contains(sentence)) {
                continue;
            }
            String content = cleanClause(sentence);
            if (DEBUG_REQUEST.matcher(content).matches()) {
                incidentPurpose = content.replaceFirst("[을를]$", "") + " 제시";
                represented.add(sentence);
                continue;
            }
            var explanation = RequestClauses.explanation(sentence);
            if (explanation.isPresent() && !architectureRequest && decision == null && !compareWithCode) {
                if (incidentPurpose == null) {
                    incidentPurpose = explanation.get().purpose();
                } else {
                    conditions.add("필수 포함 내용: " + explanation.get().purpose());
                }
                represented.add(sentence);
                continue;
            }
            var steps = DEBUG_STEPS.matcher(content);
            if (!failure.isEmpty() && steps.matches()) {
                incidentPurpose = failure + " " + intentTitle;
                conditions.add("필수 포함 내용: " + steps.group(1));
                represented.add(sentence);
                continue;
            }
            if (content.matches("그리고|근데|그런데")) {
                represented.add(sentence);
                continue;
            }
            if (costIssue) {
                var incorrect = INCORRECT_SAVINGS.matcher(content);
                if (incorrect.find() && !content.matches(".*(?:\\d|<[A-Z_]+_).*")) {
                    String unit = incorrect.group(1);
                    incidentPurpose = "프롬프트 최적화 비용 증감 표시 오류 수정";
                    conditions.add("문제 현상: " + unit + " 증가를 절감으로 잘못 표시");
                    represented.add(sentence);
                    continue;
                }
                var fields = REQUESTED_FIELDS.matcher(content);
                if (fields.find() && !content.contains("<")) {
                    conditions.add("정보 부족 시: " + fields.group("fields").strip() + " 등 필요한 정보 입력 안내");
                    if (DEFER_OPTIMIZATION.matcher(content).find()) {
                        conditions.add("처리 기준: 추가 정보 입력 전까지 최적화 보류");
                    }
                    represented.add(sentence);
                    continue;
                }
                if (DEFER_OPTIMIZATION.matcher(content).find() && !content.matches(".*[0-9<].*")) {
                    conditions.add("처리 기준: 추가 정보 입력 전까지 최적화 보류");
                    represented.add(sentence);
                    continue;
                }
            }
            var repeated = REPEATED_ERROR.matcher(content);
            if (repeated.matches()) {
                String subject = repeated.group("event") + " 직후 " + repeated.group("service") + " " + repeated.group("error");
                incidentPurpose = subject + " " + intentTitle;
                conditions.add("문제 현상: " + subject + " 반복 발생");
                conditions.add("영향: " + requirement(repeated.group("impact")));
                represented.add(sentence);
                continue;
            }
            if (content.endsWith("까지 정상 동작") || content.endsWith("동일 증상 지속")) {
                conditions.add((content.endsWith("동일 증상 지속") ? "이전 시도: " : "정상 동작 이력: ") + content);
                represented.add(sentence);
                continue;
            }
            if (content.endsWith("코드로 재작성")) {
                incidentPurpose = content;
                represented.add(sentence);
                continue;
            }
            if (!error.isEmpty() && content.equals(error + " 발생") && DISCONNECTED_CLIENT.matcher(text).find()) {
                represented.add(sentence);
                continue;
            }
            var trigger = TRIGGER.matcher(content);
            if (!error.isEmpty() && !rule("repeat.extra").matcher(content).find()
                    && (DISCONNECTED_CLIENT.matcher(content).find() || content.contains(error) && trigger.find())) {
                String condition = DISCONNECTED_CLIENT.matcher(content).find() ? text("repeat.disconnect") + " 시" : trigger.group(1);
                conditions.add("핵심 상황: " + condition + " " + error + " 발생");
                represented.add(sentence);
                continue;
            }
            if (isStandaloneComparison(content)) {
                represented.add(sentence);
                continue;
            }
            if (operation.isPresent() && operation.get().source().equals(sentence)) {
                var event = operation.get();
                conditions.addAll(event.conditions());
                represented.add(sentence);
                continue;
            }
            if (compareWithCode && hasNamedComparison(sentence) && rule("repeat.code").matcher(sentence).find()
                    && !rule("repeat.extra").matcher(sentence).find()) {
                represented.add(sentence);
                continue;
            }
            String topic = requirement(sentence);
            if (REQUIRED.matcher(content).find() || topic.endsWith(" 금지") || topic.endsWith(" 불가")) {
                conditions.add("필수 조건: " + topic);
                represented.add(sentence);
            } else if (SYMPTOM.matcher(topic).find() && (CONDITION.matcher(content).find()
                    || topic.matches(".*(?:급증|증가|급감|감소|발생|끊김|실패|지연|중단|초과|정지|중복)$"))) {
                conditions.add("문제 현상: " + topic);
                represented.add(sentence);
            }
        }
        constraints.addAll(conditions);

        for (String comparison : comparisons) {
            String description = compareWithCode ? RepeatedOperation.describe(comparison, stack) : comparison;
            constraints.add("비교 검토 대상: " + description);
        }

        String purpose = decision == null ? compactPurpose(goals, sentences, intentTitle) : decision.purpose(intentTitle);
        if (!comparisons.isEmpty()) {
            for (String sentence : sentences) {
                var use = COMPARISON_USE.matcher(sentence);
                var criteria = COMPARISON_CRITERIA.matcher(sentence);
                if (criteria.find()) {
                    constraints.add("비교 기준: " + criteria.group("criteria").strip());
                    if (use.find() && intentTitle.equals(text("intent.decision")) && hasNamedComparison(sentence)) {
                        purpose = use.group("use").strip() + " 비교 및 추천";
                        represented.add(sentence);
                    }
                }
            }
        }
        if (notice != null) {
            purpose = notice.purpose();
        } else if (architecture != null) {
            purpose = architecture.purpose();
        } else if (operation.isPresent()) {
            purpose = operation.get().purpose(intentTitle);
        } else if (incidentPurpose != null) {
            purpose = incidentPurpose;
        }
        if ((text("intent.draft").equals(intentTitle) || text("intent.summary").equals(intentTitle) || text("intent.implementation").equals(intentTitle))
                && purpose.endsWith(" " + intentTitle)) {
            String subject = purpose.substring(0, purpose.length() - intentTitle.length() - 1)
                .replaceFirst("[을를]$", "").strip();
            for (String goal : goals) {
                String request = requirement(goal).replaceFirst("[을를]?\\s+(?:작성|정리|요약|구현)$", "")
                    .replaceFirst("[을를]$", "");
                if (request.equals(subject)) {
                    represented.add(goal);
                    purpose = subject + " " + intentTitle;
                }
            }
        }
        String firstWord = intentTitle.split(" ", 2)[0];
        String overlap = firstWord + " " + intentTitle;
        if (purpose.equals(overlap) || purpose.endsWith(" " + overlap)) {
            purpose = purpose.substring(0, purpose.length() - overlap.length()) + intentTitle;
        }
        return new Details(purpose, List.copyOf(constraints), List.copyOf(represented), alternatives);
    }

    private static boolean isStandaloneComparison(String content) {
        return Stream.of(DIRECT_COMPARISON, JOINED_COMPARISON).anyMatch(pattern -> {
            var comparison = pattern.matcher(content);
            return comparison.lookingAt() && content.substring(comparison.end()).strip().matches(
                "(?:(?:의|을|를)?\\s*(?:비교|차이|장단점)(?:도|을|를)?\\s*(?:포함|정리)?)?");
        });
    }

    private static Architecture architecture(List<String> sentences) {
        var source = sentences.stream().filter(PromptDetails::requestsArchitecture)
            .filter(sentence -> REQUEST_ENDING.matcher(sentence).find()).findFirst()
            .orElseGet(() -> sentences.stream().filter(PromptDetails::requestsArchitecture).findFirst().orElse(sentences.getFirst()));
        String subject = NounPhraseNormalizer.finish(cleanClause(source));
        var authoring = AUTHORING_ENDING.matcher(subject);
        String topic = authoring.find() ? subject.substring(0, authoring.start()).strip() : subject;
        var design = DESIGN_WITH_DELIVERABLE.matcher(topic);
        if (design.matches()) {
            String context = design.group("context").replace("환경에서 ", "환경 ");
            String approach = design.group("design");
            String deliverable = design.group("deliverable");
            String integration = context.replaceFirst("(?<=[A-Za-z])(?:와|과)\\s+(?=[A-Za-z].*\\s간\\s)", "-");
            String purpose = integration + " 아키텍처 설계 및 " + deliverable + " 작성";
            String scope = context + "(" + approach.replaceAll("\\s+(?:및|와|과)\\s+", ", ") + " 아키텍처) 및 " + deliverable;
            return new Architecture(purpose, scope, source);
        }
        return new Architecture(ARCHITECTURE_PURPOSE, subject, source);
    }

    static String contentKey(String bullet) {
        String content = SLOT_LABEL.matcher(bullet).replaceFirst("");
        content = content.replaceFirst("^(?:문제 현상|고려 사항)\\s*[:：]\\s*", "");
        return requirement(content).replaceAll("\\s+", " ").strip();
    }

    static String requirement(String sentence) {
        String content = stripOutputDirective(sentence);
        content = cleanEnding(NounPhraseNormalizer.normalize(content));
        content = REQUIRED_ENDING.matcher(content).replaceFirst("");
        return NounPhraseNormalizer.finish(INCLUDE_ENDING.matcher(content).replaceFirst(" 포함").strip());
    }

    private static String compactPurpose(List<String> goals, List<String> sentences, String intentTitle) {
        return Stream.concat(goals.stream(), sentences.stream())
            .filter(sentence -> !REQUIRED.matcher(sentence).find() && REQUEST_ENDING.matcher(sentence).find())
            .map(sentence -> {
                String[] clauses = CLAUSES.split(NounPhraseNormalizer.finish(cleanClause(sentence)));
                String topic = clauses[clauses.length - 1].strip();
                return PURPOSE_TAIL.matcher(topic).replaceFirst("").strip().replaceFirst("[을를]$", "");
            })
            .filter(topic -> !topic.isBlank() && topic.length() <= 65 && !AUXILIARY_REQUEST.matcher(topic).find())
            .findFirst()
            .or(() -> goals.stream()
                .filter(goal -> !CONDITION.matcher(goal).find() && !goal.matches(".*[.!?。！？]$"))
                .map(PromptDetails::cleanClause)
                .filter(topic -> !topic.isBlank() && topic.length() <= 40)
                .findFirst())
            .map(topic -> topic.endsWith(intentTitle) || topic.endsWith(" 방법") ? topic : topic + " " + intentTitle)
            .orElse(intentTitle);
    }

    private static String cleanClause(String sentence) {
        return cleanEnding(stripOutputDirective(sentence));
    }

    private static String stripOutputDirective(String sentence) {
        String content = NounPhraseNormalizer.sharedReview(CONNECTOR.matcher(sentence).replaceFirst(""));
        var output = OUTPUT_DIRECTIVE.matcher(content);
        if (output.find()) {
            return content.substring(0, output.start()).strip().replaceFirst("[을를]$", "");
        }
        return content;
    }

    private static String cleanEnding(String content) {
        content = WORRY_ENDING.matcher(content).replaceFirst(" 우려");
        var ending = REQUEST_ENDING.matcher(content);
        if (ending.find()) {
            return ACTION_PARTICLE.matcher(content.substring(0, ending.start()).strip()).replaceFirst("${action}");
        }
        return content.replaceFirst("[.!?。！？]+$", "").strip();
    }

    record Details(String purpose, List<String> constraints, List<String> represented, String alternatives) {
        boolean compareWithCode() { return !alternatives.isEmpty(); }
    }
    private record Architecture(String purpose, String requirement, String source) {}
}
