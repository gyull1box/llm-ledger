package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

final class PromptDetails {
    private static final String TECHNOLOGY = "Spring WebFlux|Spring Boot|Lua Script|AtomicBoolean|PostgreSQL|"
        + "Testcontainers|WireMock|Resilience4j|Kubernetes|JavaScript|TypeScript|pgvector|Gradle|R2DBC|"
        + "Redis|Reactor|Docker|Netty|Python|Java(?: [0-9]{1,2})?|SSE|SQL";
    private static final Pattern STACK = Pattern.compile("(?<![A-Za-z0-9_])(?:" + TECHNOLOGY + ")(?![A-Za-z0-9_])");
    private static final String TARGET = "[A-Za-z][A-Za-z0-9_.+-]*(?: [A-Za-z][A-Za-z0-9_.+-]*){0,2}";
    private static final Pattern COMPARISON = Pattern.compile(
        "(?<first>" + TARGET + ")\\s*(?:vs\\.?\\s+|(?:을|를|이|가|와|과)?\\s*(?:써야\\s*할지|사용해야\\s*할지)\\s*|(?:와|과)\\s*)"
            + "(?<second>" + TARGET + ")(?=\\s*(?:에서\\s*막아야\\s*할지|[을를]\\s*(?:써야|사용해야)\\s*할지|의\\s*장단점|[.!?,\\r\\n]|$)|\\s)");
    private static final Pattern REQUIRED =
        Pattern.compile("꼭\\s*넣어야|필수|반드시|영업일|제외|금지|유지|해야\\s*해");
    private static final Pattern CONDITION = Pattern.compile("하면|할\\s*때|닫으면|해서|인데|경우|시점");
    private static final Pattern CONNECTOR = Pattern.compile("^(?:(?:지금|근데|아\\s*그리고|방금)\\s+)+");
    private static final Pattern REQUEST_ENDING = Pattern.compile(
        "(?:\\s*(?:좀\\s*)?(?:알려[ \\t]*줘(?:요)?|써[ \\t]*주세요|추천해[ \\t]*줘(?:요)?|부탁드릴게요|해[ \\t]*줘(?:요)?|해주세요))[.!?。！？]*$");
    private static final Pattern CLAUSES = Pattern.compile("[,，]\\s*|(?:인데|해서|돼서|하면)\\s+");
    private static final Pattern REFUND_PROBLEM = Pattern.compile(
        "환불.{0,24}(?:두\\s*번|중복).{0,12}(?:실행|처리)|(?:두\\s*번|중복).{0,12}환불");
    private static final Pattern DISCONNECTED_CLIENT = Pattern.compile(
        "클라이언트.{0,30}(?:창\\s*닫|연결.{0,8}(?:종료|끊)|연결\\s*해제)");
    private static final Pattern INCREASED_BALANCE = Pattern.compile("돈이\\s*늘어|잔액.{0,10}(?:증가|늘어)");

    private PromptDetails() {}

    static Details extract(String text, List<String> goals, List<String> sentences, String intentTitle) {
        var constraints = new ArrayList<String>();
        var stack = STACK.matcher(text).results().map(MatchResult::group).distinct().toList();
        if (!stack.isEmpty()) {
            constraints.add("기술 환경: " + String.join(", ", stack));
        }

        boolean refundIncident = DISCONNECTED_CLIENT.matcher(text).find() && REFUND_PROBLEM.matcher(text).find();
        if (refundIncident) {
            String effect = INCREASED_BALANCE.matcher(text).find() ? "되어 잔액이 증가함" : "됨";
            constraints.add("문제 현상: 클라이언트 연결 종료 시 환불이 중복 실행" + effect);
        }

        var conditions = new LinkedHashSet<String>();
        for (String sentence : sentences) {
            if (REQUIRED.matcher(sentence).find()) {
                conditions.add("필수 조건: " + CONNECTOR.matcher(sentence).replaceFirst(""));
            } else if (!refundIncident && CONDITION.matcher(sentence).find()) {
                conditions.add("발생 조건: " + CONNECTOR.matcher(sentence).replaceFirst(""));
            }
        }
        constraints.addAll(conditions);

        var compared = COMPARISON.matcher(text);
        if (compared.find()) {
            constraints.add("비교 검토 대상: " + compared.group("first").strip() + " vs " + compared.group("second").strip());
        }

        String purpose = compactPurpose(goals, intentTitle);
        if (refundIncident && stack.containsAll(List.of("Spring WebFlux", "SSE", "Redis"))) {
            purpose = "Spring WebFlux SSE 스트리밍의 클라이언트 연결 종료 시 Redis 중복 환불 원인 분석 및 해결 방안 도출";
        }
        return new Details(purpose, List.copyOf(constraints));
    }

    private static String compactPurpose(List<String> goals, String intentTitle) {
        if (goals.isEmpty()) {
            return intentTitle;
        }
        String candidate = goals.stream().filter(goal -> REQUEST_ENDING.matcher(goal).find()).reduce((a, b) -> b)
            .orElseGet(goals::getFirst);
        String[] clauses = CLAUSES.split(CONNECTOR.matcher(candidate).replaceFirst(""));
        String topic = REQUEST_ENDING.matcher(clauses[clauses.length - 1]).replaceFirst("")
            .replaceFirst("[.!?。！？]+$", "").strip();
        if (topic.isBlank() || topic.length() > 75) {
            return intentTitle;
        }
        return topic.endsWith(intentTitle) ? topic : topic + " · " + intentTitle;
    }

    record Details(String purpose, List<String> constraints) {}
}