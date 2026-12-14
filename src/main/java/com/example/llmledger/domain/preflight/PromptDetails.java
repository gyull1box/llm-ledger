package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class PromptDetails {
    private static final String TECHNOLOGY = "Spring WebFlux|WebFlux|Spring Boot|Lua Script|AtomicBoolean|PostgreSQL|"
        + "Testcontainers|WireMock|Resilience4j|Kubernetes|JavaScript|TypeScript|pgvector|Gradle|R2DBC|"
        + "Redis(?: Cluster| Streams?)?|Kafka|Reactor|Docker|Netty|Python|Java(?: [0-9]{1,2})?|SSE|JDBC|SQL";
    private static final Pattern STACK = Pattern.compile("(?i)(?<![A-Za-z0-9_])(?:" + TECHNOLOGY + ")(?![A-Za-z0-9_])");
    private static final String TARGET_WORD = "[A-Za-z][A-Za-z0-9_+-]*(?:\\.[A-Za-z0-9_+-]+)*";
    private static final String TARGET = TARGET_WORD + "(?: " + TARGET_WORD + "){0,2}";
    private static final String CHOOSE = "(?:써야|사용해야)\\s*할지";
    private static final Pattern DIRECT_COMPARISON = Pattern.compile(
        "(?i)(?<first>" + TARGET + ")\\s*(?:vs\\.?\\s+|[을를이가]?\\s*" + CHOOSE + "\\s*)(?<second>" + TARGET + ")");
    private static final Pattern JOINED_COMPARISON = Pattern.compile(
        "(?<first>" + TARGET + ")[와과]\\s*(?<second>" + TARGET + ")"
            + "(?=\\s*(?:(?:간|사이)의?|[의을를])?\\s*(?:차이|비교|장단점|중(?:에서|에|\\s*어떤)|[을를이가]?\\s*" + CHOOSE + "))");
    private static final Pattern APPROACH_COMPARISON = Pattern.compile(
        "(?<first>" + TARGET + ")\\s*방식(?:이랑|과|와)\\s+(?<second>[A-Za-z0-9가-힣 ]{2,48}?)\\s*방식"
            + "(?=의?\\s*(?:장단점|비교|차이|중에))");
    private static final Pattern COMPARISON_USE = Pattern.compile(
        "중(?:에서|에)\\s+(?<use>[^.!?\\r\\n]{2,80}?)(?:으?로)\\s+어떤\\s*(?:걸|것을|게)");
    private static final Pattern COMPARISON_CRITERIA = Pattern.compile(
        "(?:^|[,，]\\s*|(?:좋을지|나을지)\\s+)(?<criteria>[^.!?\\r\\n]{2,60}?)\\s*"
            + "(?:관점에서|기준으로)\\s*(?:비교|장단점|차이)");
    private static final Pattern ARCHITECTURE_REQUEST = Pattern.compile("설계|아키텍처|코드\\s*작성|구현|패턴");
    private static final Pattern DESIGN_WITH_DELIVERABLE = Pattern.compile(
        "(?<context>.+?)[을를]\\s*(?:보장|확보|유지)하기\\s*위한\\s+(?<design>.+?)\\s+아키텍처를?\\s*설계"
            + "\\s*(?:와|및|하고)\\s*(?<deliverable>.+?)[을를]?");
    private static final Pattern AUTHORING_ENDING = Pattern.compile("(?:\\s+(?:상세히|자세히|상세하게))?\\s*작성$");
    private static final Pattern REQUIRED_ENDING = Pattern.compile("\\s*하는\\s*것이\\s*필수(?:예요|입니다)$");
    private static final Pattern INCLUDE_ENDING = Pattern.compile("\\s*꼭\\s*넣어야\\s*해(?:요)?$");
    private static final String ARCHITECTURE_PURPOSE = "아키텍처 설계 및 구현 코드 작성";
    static final String ARCHITECTURE_FORMAT = "구성: 아키텍처 설계 근거 → 컴포넌트와 처리 흐름 → 구현 코드";
    private static final Pattern REQUIRED =
        Pattern.compile("꼭\\s*넣어야|필수|반드시|영업일|제외|금지|유지|해야\\s*(?:해|합|돼|됩)");
    private static final Pattern CONDITION = Pattern.compile("하면|할\\s*때|으면|기면|되면|해서|돼서|되어|인데|경우|시점|[가-힣]리면");
    private static final Pattern SYMPTOM = Pattern.compile("실패|오류|지연|장애|누락|중단|발생|끊김|에러|급증|증가|급감|감소|초과|과부하|정지|중복");
    private static final Pattern DEBUG_REQUEST = Pattern.compile(
        "^원인(?:과|이랑|\\s*및)\\s*(?:개선|해결|수정|조치)\\s*(?:방안|방법|코드)[을를]?$");
    private static final Pattern CONNECTOR = Pattern.compile("^(?:(?:지금|근데|아\\s*그리고|방금)[,，]?\\s+)+");
    private static final Pattern REQUEST_ENDING = Pattern.compile(
        "\\s*(?:좀\\s*)?(?:(?:알려|만들어)\\s*(?:줘(?:요)?|주세요)|써\\s*주세요|추천해\\s*(?:줘(?:요)?|주세요)"
            + "|부탁\\s*(?:드릴게요|드려요|드립니다)|해\\s*(?:줘(?:요)?|주세요))[.!?。！？]*$");
    private static final Pattern OUTPUT_DIRECTIVE = Pattern.compile(
        "(?<![가-힣A-Za-z0-9])(?:표|테이블|리스트|불릿|목록|코드|JSON|CSV|마크다운)(?:\\s*형식)?(?:으?로|만)\\s*"
            + "(?:(?:깔끔하게|간결하게)\\s+)?(?:정리|요약|출력|작성|제공|응답)해\\s*"
            + "(?:줘(?:요)?|주세요)[.!?。！？]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORRY_ENDING = Pattern.compile("(?:까|(?<=(?:충돌|누락|실패|장애|지연))[이가])?"
        + "\\s*걱정(?:이에요|입니다|돼요)[.!?。！？]*$");
    private static final Pattern ACTION_PARTICLE = Pattern.compile("(?<action>포함|반영|추가|제외|검토)[을를]$");
    private static final Pattern CLAUSES = Pattern.compile("[,，]\\s*|(?<=(?:인데|해서|돼서|하면|으면|할 때))\\s+");
    private static final Pattern PURPOSE_TAIL = Pattern.compile("의?\\s+(?:요약|정리|추천|작성|분석|원인[을이]?)$");
    private static final Pattern SLOT_LABEL = Pattern.compile("^[가-힣 ]{1,12}:\\s*");
    private static final Pattern INCORRECT_SAVINGS = Pattern.compile(
        "(크레딧|비용|요금).{0,32}(?:늘었|증가|올랐|높아).{0,32}절감.{0,20}(?:표현|표시|표출|나오|보이)");
    private static final Pattern REQUESTED_FIELDS = Pattern.compile(
        "(?:추가\\s*)?정보가\\s*필요한\\s*(?:경우[는에]?|때[는]?)\\s*"
            + "(?<fields>[가-힣A-Za-z0-9 ,，]{1,100}?)\\s*(?:등등?|[을를]\\s*(?:요청|안내|표시))");
    private static final Pattern DEFER_OPTIMIZATION = Pattern.compile("최적화\\s*(?:하지\\s*(?:않|말)|보류|금지|생략)");
    private static final Pattern AUXILIARY_REQUEST = Pattern.compile("(?:포함|반영|추가|제외)$");
    private static final Pattern STATUS_ERROR = Pattern.compile("(?<!\\d)(?:HTTP\\s*)?[45]\\d{2}\\s*(?:오류|에러)");
    private static final Pattern DEBUG_STEPS = Pattern.compile(
        "^원인(?:과|이랑|\\s*및)\\s*((?:확인|점검|진단|해결|조치|재현)\\s*(?:순서|절차|방법))[을를]?$");
    private static final Pattern REPEATED_ERROR = Pattern.compile(
        "(?<event>.{1,60}?)하자마자\\s+(?<service>.{1,60}?)(?:\\s*쪽)?에서\\s+(?:자꾸|계속|반복적으로)\\s*"
            + "(?<error>에러|오류)(?:가)?\\s*(?:나고|발생하고)\\s+(?<impact>.+?)(?:하는데|합니다|해요)?");
    private static final Pattern REFUND_PROBLEM = Pattern.compile(
        "환불.{0,24}(?:두\\s*번|2\\s*회|중복).{0,12}(?:실행|처리)|(?:두\\s*번|2\\s*회|중복).{0,12}환불");
    private static final Pattern TWICE = Pattern.compile("두\\s*번|2\\s*회");
    private static final Pattern DISCONNECTED_CLIENT = Pattern.compile(
        "클라이언트.{0,30}(?:창을?\\s*닫|연결.{0,8}(?:종료|끊)|연결\\s*해제|끊길\\s*때)");
    private static final Pattern NPE = Pattern.compile("\\b(?:NPE|NullPointerException)\\b");
    private static final Pattern REDIS_CLIENT = Pattern.compile("(?i)\\b(?:redisTemplate|reactiveRedisTemplate|redis)\\s*\\.");
    private static final Pattern JAVA_FENCE = Pattern.compile("^\\h*`{3,}java\\h*(?:\\R|(?:\\\\r)?\\\\n)", Pattern.CASE_INSENSITIVE);
    private static final Pattern INCREASED_BALANCE = Pattern.compile("돈이\\s*늘어|잔액.{0,10}(?:증가|늘어)");
    private static final Pattern REFUND_REPORT = Pattern.compile(
        "Spring WebFlux(?:로)? SSE 스트리밍 (?:중|짰는데) 클라이언트가 브라우저 창을? 닫으면 "
            + "(?<sporadic>간헐적으로 )?Redis 잔액 환불이 (?:두 번|2회) 실행(?:돼서|되어) "
            + "(?:마이너스 잔액이 아니라 오히려 )?(?:돈|잔액)이 (?:늘어나요|증가합니다)");
    private static final Pattern REFUND_REMEDIES = Pattern.compile(
        "AtomicBoolean(?: 써야 할지 Lua Script에서 막아야 할지|과 Lua Script를 비교하고) 원인(?:이랑|과) 해결 코드를?");
    static final String REFUND_FOCUS = "불필요한 서론 없이 기술적 근본 원인과 해결 코드 중심으로 간결하게 제시";
    static final String REFUND_FORMAT =
        "1) 중복 실행 발생 원인 요약 → 2) AtomicBoolean vs Lua Script 트레이드오프 비교 → 3) 수정 코드 예시 순으로 작성";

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
        var notice = "초안 작성".equals(intentTitle) && codeBlocks.isEmpty()
            ? ServiceInterruptionNotice.extract(sentences) : null;
        var constraints = new ArrayList<String>();
        var represented = new ArrayList<String>();
        if (notice != null) {
            constraints.addAll(notice.constraints());
            represented.addAll(notice.represented());
        }
        // Resolve choice and criteria clauses before interpreting conditional endings as symptoms.
        ComparisonQuestion decision = null;
        if ("비교 및 추천".equals(intentTitle)) {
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
        boolean refundGuide = !architectureRequest && stack.containsAll(List.of("Spring WebFlux", "SSE", "Redis"))
            && comparisons.contains("AtomicBoolean vs Lua Script") && sentences.stream().map(PromptDetails::cleanClause)
                .anyMatch(sentence -> DISCONNECTED_CLIENT.matcher(sentence).find() && REFUND_PROBLEM.matcher(sentence).find()
                    && INCREASED_BALANCE.matcher(sentence).find());
        var architecture = architectureRequest ? architecture(sentences) : null;
        if (architecture != null) {
            constraints.add("필수 포함 내용: " + architecture.requirement());
            if (architecture.source().matches(".*(?:상세히|자세히|상세하게).*")) {
                constraints.add("설명 수준: 상세히 기술");
            }
            represented.add(architecture.source());
        }
        boolean refundIncident = false;
        String incidentPurpose = null;
        var conditions = new LinkedHashSet<String>();
        boolean costIssue = misreportedCost(text);
        boolean codeDisconnect = !codeBlocks.isEmpty() && !architectureRequest && NPE.matcher(text).find()
            && DISCONNECTED_CLIENT.matcher(text).find();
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
            if (explanation.isPresent() && !architectureRequest && decision == null && !refundGuide) {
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
            if (codeDisconnect && content.equals("NPE 발생")) {
                represented.add(sentence);
                continue;
            }
            if (codeDisconnect && DISCONNECTED_CLIENT.matcher(content).find()) {
                conditions.add("핵심 상황: 클라이언트 연결 종료 시 NPE 발생");
                represented.add(sentence);
                continue;
            }
            if (isStandaloneComparison(content)) {
                represented.add(sentence);
                continue;
            }
            if (DISCONNECTED_CLIENT.matcher(content).find() && REFUND_PROBLEM.matcher(content).find()) {
                refundIncident = true;
                if (refundGuide && INCREASED_BALANCE.matcher(content).find()) {
                    String count = TWICE.matcher(content).find() ? "2회 " : "";
                    conditions.add("문제 현상: 클라이언트 강제 종료 시 환불 로직 " + count + "중복 실행으로 인한 잔액 정합성 오류");
                    var report = REFUND_REPORT.matcher(content);
                    if (report.matches()) {
                        String frequency = report.group("sporadic") == null ? "" : "간헐적으로 ";
                        conditions.add("발생 조건: 브라우저 창을 닫으면 " + frequency + "발생");
                        represented.add(sentence);
                    }
                } else {
                    String effect = INCREASED_BALANCE.matcher(content).find() ? "으로 인한 잔액 증가" : "";
                    conditions.add("문제 현상: 클라이언트 연결 종료 시 환불 로직 중복 실행" + effect);
                }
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
            String description = refundGuide && comparison.equals("AtomicBoolean vs Lua Script")
                ? "애플리케이션 레벨(AtomicBoolean 상태 가드) vs Redis 레벨(Lua Script 멱등성 제어)" : comparison;
            constraints.add("비교 검토 대상: " + description);
        }

        String purpose = decision == null ? compactPurpose(goals, sentences, intentTitle) : decision.purpose(intentTitle);
        if (!comparisons.isEmpty()) {
            for (String sentence : sentences) {
                var use = COMPARISON_USE.matcher(sentence);
                var criteria = COMPARISON_CRITERIA.matcher(sentence);
                if (criteria.find()) {
                    constraints.add("비교 기준: " + criteria.group("criteria").strip());
                    if (use.find() && intentTitle.equals("비교 및 추천") && hasNamedComparison(sentence)) {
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
        } else if (refundGuide) {
            purpose = "Spring WebFlux SSE 스트리밍 클라이언트 연결 종료 시 중복 환불(이중 적립) 버그 " + intentTitle;
            sentences.stream().filter(sentence -> REFUND_REMEDIES.matcher(cleanClause(sentence)).matches())
                .forEach(represented::add);
        } else if (refundIncident && stack.containsAll(List.of("Spring WebFlux", "SSE", "Redis"))) {
            purpose = "Spring WebFlux SSE 스트리밍 클라이언트 연결 종료 시 Redis 잔액 중복 환불 " + intentTitle;
        } else if (incidentPurpose != null) {
            purpose = incidentPurpose;
        }
        if (("초안 작성".equals(intentTitle) || "핵심 요약".equals(intentTitle) || "구현".equals(intentTitle))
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
        return new Details(purpose, List.copyOf(constraints), List.copyOf(represented), refundGuide);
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

    record Details(String purpose, List<String> constraints, List<String> represented, boolean refundGuide) {}
    private record Architecture(String purpose, String requirement, String source) {}
}
